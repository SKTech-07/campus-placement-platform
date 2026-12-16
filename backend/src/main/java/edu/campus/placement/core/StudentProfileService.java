package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import java.time.Clock;
import java.time.Year;
import java.time.ZoneId;
import java.util.Objects;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class StudentProfileService {
    private final Profiles profiles;
    private final DepartmentService departments;
    private final Clock clock;

    StudentProfileService(Profiles profiles, DepartmentService departments, Clock clock) {
        this.profiles = profiles;
        this.departments = departments;
        this.clock = clock;
    }

    @PreAuthorize("hasRole('STUDENT') and #user == principal")
    public StudentProfile.View me(User user) {
        var profile = profiles.findByUserId(user.id()).orElseThrow(StudentProfileService::missing);
        return profile.view(user.fullName(), user.email());
    }

    @PreAuthorize("hasRole('STUDENT') and #user == principal")
    @Retryable(includes = PessimisticLockingFailureException.class, maxRetries = 1, delay = 0)
    @Transactional
    public StudentProfile.View update(User user, StudentProfile.Fields fields) {
        var profile = profiles.lockOwn(user.id()).orElseThrow(StudentProfileService::missing);
        int year = Year.now(clock.withZone(ZoneId.of("Asia/Kolkata"))).getValue();
        Short graduationYear = fields.graduationYear();
        if (graduationYear != null && (graduationYear < year || graduationYear > year + 8)) {
            throw ApiFailure.invalid("graduationYear", "Use the current year through eight years ahead");
        }
        Long departmentId = fields.departmentId();
        if (departmentId != null && !Objects.equals(profile.departmentId, departmentId)
                && !departments.isActive(departmentId)) {
            throw ApiFailure.invalid("departmentId", "Select an active department");
        }
        profile.update(fields);
        return profile.view(user.fullName(), user.email());
    }

    @PreAuthorize("hasRole('ADMIN') and #admin == principal")
    @Retryable(includes = PessimisticLockingFailureException.class, maxRetries = 1, delay = 0)
    @Transactional
    public StudentProfile.View verify(long profileId, User admin, boolean verified) {
        var profile = profiles.lockProfile(profileId).orElseThrow(StudentProfileService::missing);
        profile.verify(verified, admin.id(), clock.instant());
        var account = profiles.accountDetails(profile.userId).orElseThrow(StudentProfileService::missing);
        return profile.view(account.fullName(), account.email());
    }

    private static ApiFailure missing() {
        return new ApiFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "Record not found");
    }
}
