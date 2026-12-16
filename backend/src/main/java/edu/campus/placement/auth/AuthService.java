package edu.campus.placement.auth;

import org.springframework.scheduling.annotation.Scheduled;
import edu.campus.placement.common.ApiFailure;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class AuthService {
    public record User(long id,String fullName,String email,String role,boolean mustChangePassword) {
        static User of(Account a) { return new User(a.id,a.fullName,a.email,a.role.name(),a.mustChangePassword); }
    }
    record Session(String access,String refresh,User user) {}
    private final Accounts accounts;
    private final JdbcTemplate jdbc;
    private final BCryptPasswordEncoder encoder;
    private final AccessTokens access;
    private final Clock clock;
    private final long grace;
    private final SecureRandom random = new SecureRandom();

    AuthService(Accounts accounts, JdbcTemplate jdbc, BCryptPasswordEncoder encoder, AccessTokens access,
                Clock clock,@Value("${REFRESH_REUSE_GRACE_SECONDS:10}") long grace) {
        this.accounts=accounts; this.jdbc=jdbc; this.encoder=encoder; this.access=access; this.clock=clock;
        if (grace<0) throw new IllegalArgumentException("Invalid refresh grace period");
        this.grace=grace;
    }

    static String email(String value) { return value.strip().toLowerCase(Locale.ROOT); }

    @Transactional
    public User register(String name,String email,String password,String registration,Account.Role role) {
        PasswordPolicy.validate(password);
        var account=accounts.saveAndFlush(new Account(name.strip(),email(email),encoder.encode(password),role));
        if (role==Account.Role.STUDENT) {
            var now=Timestamp.from(clock.instant());
            jdbc.update("INSERT INTO student_profiles (user_id,registration_number,created_at,updated_at) VALUES (?,?,?,?)",
                    account.id,registration.strip(),now,now);
        }
        return User.of(account);
    }

    @Transactional
    public void bootstrap(String email,String password) {
        if (accounts.existsByRole(Account.Role.ADMIN)) return;
        if (email.isBlank() && password.isEmpty()) return;
        if (!email.matches("[^\\s@]+@[^\\s@]+") || email.length()>150)
            throw new IllegalStateException("Supply a valid ADMIN_EMAIL");
        register("Placement administrator",email,password,null,Account.Role.ADMIN);
    }

    @Transactional
    public Session login(String email,String password) {
        var ids=jdbc.queryForList("SELECT id FROM users WHERE email=?",Long.class,email(email));
        if (ids.isEmpty()) throw ApiFailure.unauthorized();
        var a=accounts.lockById(ids.getFirst()).orElseThrow(ApiFailure::unauthorized);
        if (!a.active || password.getBytes(StandardCharsets.UTF_8).length>72 || !encoder.matches(password,a.passwordHash))
            throw ApiFailure.unauthorized();
        return issue(a,clock.instant());
    }

    static String hash(String raw) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private Session issue(Account user,Instant now) {
        byte[] bytes=new byte[32];
        random.nextBytes(bytes);
        String raw=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        jdbc.update("INSERT INTO refresh_tokens(user_id,token_hash,expires_at,created_at) VALUES (?,?,?,?)",
                user.id,hash(raw),Timestamp.from(now.plus(Duration.ofDays(7))),Timestamp.from(now));
        return new Session(access.issue(user),raw,User.of(user));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Optional<Session> rotate(String raw,String requestId) {
        if (raw==null || raw.length()!=43) return Optional.empty();
        String digest=hash(raw);
        var ids=jdbc.queryForList("SELECT user_id FROM refresh_tokens WHERE token_hash=?",Long.class,digest);
        if (ids.isEmpty()) return Optional.empty();
        var account=accounts.lockById(ids.getFirst()).orElseThrow(ApiFailure::unauthorized);
        if (!account.active) return Optional.empty();
        Instant now=clock.instant();
        Timestamp time=Timestamp.from(now);
        int won=jdbc.update("""
                UPDATE refresh_tokens SET revoked_at=?, revoked_reason='ROTATED'
                WHERE token_hash=? AND revoked_at IS NULL AND expires_at>?
                """,time,digest,time);
        if (won==1) return Optional.of(issue(account,now));
        var rotated=jdbc.queryForList("""
                SELECT revoked_at FROM refresh_tokens WHERE token_hash=? AND expires_at>?
                AND revoked_reason='ROTATED'
                """,Timestamp.class,digest,time);
        if (!rotated.isEmpty() && !rotated.getFirst().toInstant().plusSeconds(grace).isAfter(now)) {
            revokeAll(account.id,time,"REUSE_DETECTED");
            LoggerFactory.getLogger(AuthService.class).warn("Refresh reuse userId={} time={} requestId={}",account.id,now,requestId);
        }
        return Optional.empty(); // Return normally so any revocations commit before HTTP 401.
    }

    @Scheduled(cron="0 0 3 * * *",zone="UTC")
    @Transactional
    public void expireRefreshTokens() {
        jdbc.update("DELETE FROM refresh_tokens WHERE expires_at<=?",Timestamp.from(clock.instant()));
    }

    private void revokeAll(long id,Timestamp now,String reason) {
        jdbc.update("UPDATE refresh_tokens SET revoked_at=?,revoked_reason=? WHERE user_id=? AND revoked_at IS NULL",now,reason,id);
    }

    @Transactional
    public void logout(String raw) {
        if (raw!=null && raw.length()==43) jdbc.update("""
                UPDATE refresh_tokens SET revoked_at=?,revoked_reason='LOGOUT' WHERE token_hash=? AND revoked_at IS NULL
                """,Timestamp.from(clock.instant()),hash(raw));
    }

    @Transactional
    public void change(long id,String current,String replacement) {
        var a=accounts.lockById(id).orElseThrow(ApiFailure::unauthorized);
        if (!a.active || current.getBytes(StandardCharsets.UTF_8).length>72 || !encoder.matches(current,a.passwordHash))
            throw ApiFailure.unauthorized();
        PasswordPolicy.validate(replacement);
        if (current.equals(replacement)) throw ApiFailure.invalid("newPassword","Choose a different password");
        a.passwordHash=encoder.encode(replacement);
        a.mustChangePassword=false;
        revokeAll(id,Timestamp.from(clock.instant()),"PASSWORD_CHANGE");
    }
}
