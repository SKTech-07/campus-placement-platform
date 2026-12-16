package edu.campus.placement.core;

import edu.campus.placement.common.ApiFailure;
import java.sql.SQLException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
class DepartmentService {
    private final Departments departments;

    DepartmentService(Departments departments) {
        this.departments = departments;
    }

    public Pages<Department.View> active(int page, int size, String sort) {
        var request = Pages.request(page, size, sort, "id", "name", "code");
        return Pages.of(departments.findByActiveTrue(request).map(Department::view));
    }

    public boolean isActive(long id) {
        return departments.findById(id).filter(department -> department.active).isPresent();
    }

    @PreAuthorize("hasRole('ADMIN')")
    public Pages<Department.View> all(int page, int size, String sort) {
        var request = Pages.request(page, size, sort, "id", "code", "name", "active");
        return Pages.of(departments.findAll(request).map(Department::view));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public Department.View create(String code, String name) {
        try {
            return departments.save(new Department(code.strip(), name.strip())).view();
        } catch (DataIntegrityViolationException failure) {
            // MySQL includes the submitted code in the duplicate-key message.
            if (failure.getMostSpecificCause() instanceof SQLException sql && sql.getErrorCode() == 1062) {
                throw new ApiFailure(HttpStatus.CONFLICT, "CONFLICT", "Record conflicts with existing data");
            }
            throw failure;
        }
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Retryable(includes = PessimisticLockingFailureException.class, maxRetries = 1, delay = 0)
    @Transactional
    public Department.View rename(long id, String name) {
        var department = requireDepartment(id);
        department.name = name.strip();
        return department.view();
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Retryable(includes = PessimisticLockingFailureException.class, maxRetries = 1, delay = 0)
    @Transactional
    public Department.View setActive(long id, boolean active) {
        var department = requireDepartment(id);
        department.active = active;
        return department.view();
    }

    private Department requireDepartment(long id) {
        return departments.findById(id).orElseThrow(() ->
                new ApiFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "Record not found"));
    }
}
