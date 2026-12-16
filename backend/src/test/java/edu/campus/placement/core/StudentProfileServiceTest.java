package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringJUnitConfig
class StudentProfileServiceTest {
    // January 1 in Kolkata, still December 31 in UTC.
    private static final Instant NOW = Instant.parse("2027-12-31T19:00:00Z");
    private static final User STUDENT = new User(10, "Student", "student@example.test", "STUDENT", false);
    private static final User ADMIN = new User(20, "Admin", "admin@example.test", "ADMIN", false);

    @Configuration
    @EnableMethodSecurity
    @Import(StudentProfileService.class)
    static class Config {
        @Bean Clock clock() { return Clock.fixed(NOW, ZoneOffset.UTC); }
    }

    @MockitoBean Profiles profiles;
    @MockitoBean DepartmentService departments;
    @Autowired StudentProfileService service;
    private final StudentProfile profile = new StudentProfile();

    private void signIn(User user) {
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                user, null, List.of(new SimpleGrantedAuthority("ROLE_" + user.role())));
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @BeforeEach void setup() {
        signIn(STUDENT);
        profile.id = 99L;
        profile.userId = STUDENT.id();
        profile.registrationNumber = "REG-99";
    }

    @AfterEach void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    private StudentProfile.Fields fields(long departmentId, int year, String skills) {
        return new StudentProfile.Fields("9876543210", departmentId, "BE", (short) year,
                new BigDecimal("8.50"), new BigDecimal("90"), new BigDecimal("87"), (short) 0, skills);
    }

    @Test void readsNewlyRegisteredIncompleteProfileByUserId() {
        when(profiles.findByUserId(STUDENT.id())).thenReturn(Optional.of(profile));
        var view = service.me(STUDENT);
        assertEquals(profile.id, view.id());
        assertEquals(STUDENT.id(), view.userId());
        assertEquals(STUDENT.email(), view.email());
        assertEquals(STUDENT.fullName(), view.fullName());
        assertEquals(profile.registrationNumber, view.registrationNumber());
        assertFalse(view.complete());
        assertFalse(view.academicVerified());
    }

    @Test void updatingOwnLockedRowCompletesProfileAtBothGraduationYearLimits() {
        when(profiles.lockOwn(STUDENT.id())).thenReturn(Optional.of(profile));
        when(departments.isActive(4L)).thenReturn(true);
        for (int year : List.of(2028, 2036)) {
            var input = fields(4, year, null);
            var view = service.update(STUDENT, input);
            assertTrue(view.complete());
            assertEquals(input, view.fields());
            assertEquals(year, profile.graduationYear.intValue());
        }
        verify(profiles, times(2)).lockOwn(STUDENT.id());
    }

    @Test void invalidGraduationYearLeavesAcademicDataIntact() {
        when(profiles.lockOwn(STUDENT.id())).thenReturn(Optional.of(profile));
        profile.update(fields(4, 2029, null));
        profile.verify(true, ADMIN.id(), NOW);
        for (int year : List.of(2027, 2037)) {
            var error = assertThrows(ApiFailure.class, () -> service.update(STUDENT, fields(4, year, null)));
            assertEquals("graduationYear", error.field);
            assertEquals(HttpStatus.BAD_REQUEST, error.status);
            assertEquals(2029, profile.graduationYear.intValue());
            assertTrue(profile.academicVerified);
        }
    }

    @Test void t11KeepingInactiveDepartmentPreservesVerificationOnSkillsEdit() {
        when(profiles.lockOwn(STUDENT.id())).thenReturn(Optional.of(profile));
        profile.update(fields(4, 2029, null));
        profile.verify(true, ADMIN.id(), NOW.minusSeconds(60));
        var view = service.update(STUDENT, fields(4, 2029, "Java"));
        assertEquals("Java", view.fields().skills());
        assertTrue(view.academicVerified());
        assertEquals(ADMIN.id(), view.verifiedBy());
        assertEquals(NOW.minusSeconds(60), view.verifiedAt());
        verifyNoInteractions(departments);
    }

    @Test void rejectsNewInactiveDepartmentBeforeChangingProfile() {
        when(profiles.lockOwn(STUDENT.id())).thenReturn(Optional.of(profile));
        when(departments.isActive(5L)).thenReturn(false);
        profile.update(fields(4, 2029, null));
        profile.verify(true, ADMIN.id(), NOW);
        var error = assertThrows(ApiFailure.class, () -> service.update(STUDENT, fields(5, 2030, "Java")));
        assertEquals("departmentId", error.field);
        assertEquals("VALIDATION_FAILED", error.code);
        assertEquals(4L, profile.departmentId);
        assertNull(profile.skills);
        assertTrue(profile.academicVerified);
        assertEquals(NOW, profile.verifiedAt);
    }

    @Test void academicChangeClearsVerificationAudit() {
        when(profiles.lockOwn(STUDENT.id())).thenReturn(Optional.of(profile));
        profile.update(fields(4, 2029, null));
        profile.verify(true, ADMIN.id(), NOW);
        var view = service.update(STUDENT, fields(4, 2030, null));
        assertFalse(view.academicVerified());
        assertNull(view.verifiedAt());
        assertNull(view.verifiedBy());
    }

    @Test void adminLocksByProfileIdAndUsesStudentAccountForResponse() {
        signIn(ADMIN);
        when(profiles.lockProfile(profile.id)).thenReturn(Optional.of(profile));
        when(profiles.accountDetails(STUDENT.id())).thenReturn(Optional.of(
                new Profiles.AccountDetails(STUDENT.fullName(), STUDENT.email())));
        var verified = service.verify(profile.id, ADMIN, true);
        assertEquals(STUDENT.email(), verified.email());
        assertEquals(STUDENT.fullName(), verified.fullName());
        assertTrue(verified.academicVerified());
        assertEquals(ADMIN.id(), verified.verifiedBy());
        assertEquals(NOW, verified.verifiedAt());
        var revoked = service.verify(profile.id, ADMIN, false);
        assertFalse(revoked.academicVerified());
        assertNull(revoked.verifiedAt());
        assertNull(revoked.verifiedBy());
    }

    @Test void missingRowsReturnNotFound() {
        var read = assertThrows(ApiFailure.class, () -> service.me(STUDENT));
        var update = assertThrows(ApiFailure.class, () -> service.update(STUDENT, fields(4, 2029, null)));
        signIn(ADMIN);
        var verify = assertThrows(ApiFailure.class, () -> service.verify(profile.id, ADMIN, true));
        for (var error : List.of(read, update, verify)) {
            assertEquals(HttpStatus.NOT_FOUND, error.status);
            assertEquals("NOT_FOUND", error.code);
        }
    }

    @Test void cannotSubstituteAnotherStudentOrAdministrator() {
        var other = new User(11, "Other", "other@example.test", "STUDENT", false);
        assertThrows(AccessDeniedException.class, () -> service.me(other));
        assertThrows(AccessDeniedException.class, () -> service.update(other, fields(4, 2029, null)));
        signIn(ADMIN);
        var otherAdmin = new User(21, "Other admin", "other-admin@example.test", "ADMIN", false);
        assertThrows(AccessDeniedException.class, () -> service.verify(profile.id, otherAdmin, true));
        verifyNoInteractions(profiles, departments);
    }

    @Test void methodSecurityDeniesWrongRolesBeforeRepositoryAccess() {
        var recruiter = new User(30, "Recruiter", "recruiter@example.test", "RECRUITER", false);
        for (var actor : List.of(ADMIN, recruiter)) {
            signIn(actor);
            assertThrows(AccessDeniedException.class, () -> service.me(actor));
            assertThrows(AccessDeniedException.class, () -> service.update(actor, fields(4, 2029, null)));
        }
        for (var actor : List.of(STUDENT, recruiter)) {
            signIn(actor);
            assertThrows(AccessDeniedException.class, () -> service.verify(profile.id, actor, true));
        }
        verifyNoInteractions(profiles, departments);
    }
}
