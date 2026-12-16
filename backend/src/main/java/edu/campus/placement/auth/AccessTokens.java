package edu.campus.placement.auth;

import edu.campus.placement.common.ApiFailure;
import io.jsonwebtoken.*;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class AccessTokens {
    private final Clock clock;
    private final SecretKey key;

    AccessTokens(@Value("${JWT_SECRET:}") String encoded, Clock clock) {
        this.clock = clock;
        // An unconfigured scaffold can still report health; no authenticated sessions can be issued.
        if (encoded.isEmpty()) { key = null; return; }
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded);
            if (bytes.length < 32) throw new IllegalArgumentException();
            key = new javax.crypto.spec.SecretKeySpec(bytes, "HmacSHA256");
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("JWT_SECRET must be Base64 encoding of at least 32 random bytes");
        }
    }

    String issue(Account account) {
        if (key == null) throw new IllegalStateException("JWT signing is not configured");
        Instant now = clock.instant();
        return Jwts.builder().subject(account.id.toString()).claim("role",account.role.name())
                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(900)))
                .id(UUID.randomUUID().toString()).signWith(key,Jwts.SIG.HS256).compact();
    }

    long subject(String token) {
        if (key == null) throw ApiFailure.unauthorized();
        try {
            var jwt = Jwts.parser().verifyWith(key).clock(() -> Date.from(clock.instant()))
                    .sig().clear().add(Jwts.SIG.HS256).and().build().parseSignedClaims(token);
            if (jwt.getPayload().getExpiration()==null) throw ApiFailure.unauthorized();
            return Long.parseLong(jwt.getPayload().getSubject());
        } catch (JwtException | IllegalArgumentException e) { throw ApiFailure.unauthorized(); }
    }
}
