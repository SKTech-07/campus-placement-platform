package edu.campus.placement.auth;

import static org.junit.jupiter.api.Assertions.*;
import edu.campus.placement.common.ApiFailure;
import java.time.*;
import org.junit.jupiter.api.Test;

class AccessTokensTest {
    // Public test vector, never a runtime signing key.
    static final String VECTOR="MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    @Test void passwordLimitsUseUtf8Bytes() {
        String boundary="Aa1x"+"é".repeat(34);
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(()->PasswordPolicy.validate(boundary));
        org.junit.jupiter.api.Assertions.assertThrows(edu.campus.placement.common.ApiFailure.class,
                ()->PasswordPolicy.validate(boundary+"x"));
    }
    @Test void tokenExpiresAfterFifteenMinutes() {
        Instant start=Instant.parse("2026-01-01T00:00:00Z");
        var service=new AccessTokens(VECTOR,Clock.fixed(start,ZoneOffset.UTC));
        var account=new Account(); account.id=41L; account.role=Account.Role.STUDENT;
        String token=service.issue(account);
        assertEquals(41,service.subject(token));
        var expired=new AccessTokens(VECTOR,Clock.fixed(start.plusSeconds(901),ZoneOffset.UTC));
        assertThrows(ApiFailure.class,()->expired.subject(token));
    }
    @Test void passwordLengthIsMeasuredInBytes() {
        PasswordPolicy.validate("Ab1"+"x".repeat(69));
        assertThrows(ApiFailure.class,()->PasswordPolicy.validate("Ab1"+"é".repeat(35)));
        assertThrows(ApiFailure.class,()->PasswordPolicy.validate("weak"));
    }
}
