package edu.campus.placement.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import edu.campus.placement.common.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
class AuthController {
    record Student(@NotBlank @Size(max=120) String fullName,@NotBlank @Email @Size(max=150) String email,
                   @NotBlank String password,@NotBlank @Size(max=50) String registrationNumber) {
        Student { if (email!=null) email=email.strip(); }
    }
    record Recruiter(@NotBlank @Size(max=120) String fullName,@NotBlank @Email @Size(max=150) String email,
                     @NotBlank String password) {
        Recruiter { if (email!=null) email=email.strip(); }
    }
    record Login(@NotBlank @Size(max=150) String email,@NotBlank String password) {}
    @Schema(name="PasswordChange")
    record Change(@NotBlank String currentPassword,@NotBlank String newPassword) {}
    record Tokens(String accessToken,boolean mustChangePassword) {}

    private final AuthService auth;
    private final LoginThrottle throttle;
    private final boolean secure;
    AuthController(AuthService auth,LoginThrottle throttle,@Value("${COOKIE_SECURE:false}") boolean secure,Environment env) {
        this.auth=auth; this.throttle=throttle; this.secure=secure || env.matchesProfiles("prod");
    }

    @PostMapping("/register/student") @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary="Register a student and create their incomplete academic profile")
    AuthService.User student(@Valid @RequestBody Student r) {
        return auth.register(r.fullName,r.email,r.password,r.registrationNumber,Account.Role.STUDENT);
    }
    @PostMapping("/register/recruiter") @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary="Register a recruiter")
    AuthService.User recruiter(@Valid @RequestBody Recruiter r) {
        return auth.register(r.fullName,r.email,r.password,null,Account.Role.RECRUITER);
    }

    private String cookie(String value,long age) {
        return ResponseCookie.from("refresh_token",value).path("/api/auth").httpOnly(true)
                .sameSite("Strict").secure(secure).maxAge(age).build().toString();
    }
    private Tokens response(AuthService.Session s,HttpServletResponse res) {
        res.addHeader("Set-Cookie",cookie(s.refresh(),604800));
        return new Tokens(s.access(),s.user().mustChangePassword());
    }

    @PostMapping("/login")
    @Operation(summary="Sign in and receive an access JWT and HttpOnly refresh cookie")
    Tokens login(@Valid @RequestBody Login r,HttpServletRequest req,HttpServletResponse res) {
        String email=AuthService.email(r.email), ip=req.getRemoteAddr();
        throttle.check(ip,email,res);
        try {
            var session=auth.login(email,r.password);
            throttle.succeeded(ip,email);
            return response(session,res);
        } catch (ApiFailure e) {
            if (e.status==HttpStatus.UNAUTHORIZED) throttle.failed(ip,email);
            throw e;
        } finally {
            throttle.finished(ip,email);
        }
    }

    @PostMapping(value="/refresh",consumes="application/json")
    @Operation(summary="Rotate the refresh cookie; requires an allowed Origin")
    Tokens refresh(@CookieValue(name="refresh_token",required=false) String raw,HttpServletRequest req,HttpServletResponse res) {
        return response(auth.rotate(raw,ApiErrors.requestId(req)).orElseThrow(ApiFailure::unauthorized),res);
    }
    @PostMapping(value="/logout",consumes="application/json") @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary="Revoke and clear the refresh cookie; requires an allowed Origin")
    void logout(@CookieValue(name="refresh_token",required=false) String raw,HttpServletResponse res) {
        auth.logout(raw); res.addHeader("Set-Cookie",cookie("",0));
    }
    @PostMapping("/change-password") @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary="Change own password and revoke all refresh sessions",security=@SecurityRequirement(name="bearerAuth"))
    void change(@AuthenticationPrincipal AuthService.User user,@Valid @RequestBody Change r,HttpServletResponse res) {
        auth.change(user.id(),r.currentPassword,r.newPassword);
        res.addHeader("Set-Cookie",cookie("",0));
    }
    @GetMapping("/me")
    @Operation(summary="Read the current account",security=@SecurityRequirement(name="bearerAuth"))
    AuthService.User me(@AuthenticationPrincipal AuthService.User user) { return user; }
}
