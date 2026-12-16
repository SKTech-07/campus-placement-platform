package edu.campus.placement.core;

import org.springframework.security.access.prepost.PreAuthorize;
import edu.campus.placement.common.ApiFailure;
import edu.campus.placement.auth.AuthService.User;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

@RestController @RequestMapping("/api")
class ProfileController {
    private final DepartmentService departments;
    private final StudentProfileService profiles;

    ProfileController(DepartmentService departments, StudentProfileService profiles) {
        this.departments = departments;
        this.profiles = profiles;
    }
    static ApiFailure missing() { return new ApiFailure(HttpStatus.NOT_FOUND,"NOT_FOUND","Record not found"); }
    record NewDepartment(
            @Schema(description="Unique department code, nonblank", minLength=1)
            @NotBlank @Size(max=20) String code,
            @Schema(description="Nonblank display name", minLength=1)
            @NotBlank @Size(max=100) String name) {}
    record Rename(@Schema(description="New nonblank display name", minLength=1)
                  @NotBlank @Size(max=100) String name) {}
    record Active(@Schema(description="True enables new selections, false hides the department from new selections")
                  @NotNull Boolean active) {}
    record Verify(@Schema(description="True verifies the current academic record, false removes verification and its audit fields")
                  @NotNull Boolean academicVerified) {}

    @Operation(tags="Departments", summary="List active departments",
            description="Public. Returns active departments available for new selections. Sort by id, code or name.")
    @GetMapping("/departments")
    Pages<Department.View> active(
            @Parameter(description="Zero-based page", schema=@Schema(minimum="0")) @RequestParam(defaultValue="0") int page,
            @Parameter(schema=@Schema(minimum="1",maximum="100")) @RequestParam(defaultValue="20") int size,
            @Parameter(description="Sort field with optional asc or desc direction") @RequestParam(defaultValue="name,asc") String sort) {
        return departments.active(page, size, sort);
    }
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(tags="Departments", summary="List all departments",
            description="Includes inactive departments. Sort by id, code, name or active.")
    @GetMapping("/admin/departments") @SecurityRequirement(name="bearerAuth")
    Pages<Department.View> all(
            @Parameter(description="Zero-based page", schema=@Schema(minimum="0")) @RequestParam(defaultValue="0") int page,
            @Parameter(schema=@Schema(minimum="1",maximum="100")) @RequestParam(defaultValue="20") int size,
            @Parameter(description="Sort field with optional asc or desc direction") @RequestParam(defaultValue="name,asc") String sort) {
        return departments.all(page, size, sort);
    }
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(tags="Departments", summary="Create a department",
            description="Creates an active department. The code must be unique.")
    @PostMapping("/admin/departments") @ResponseStatus(HttpStatus.CREATED) @SecurityRequirement(name="bearerAuth")
    Department.View create(@Valid @RequestBody NewDepartment r) {
        return departments.create(r.code(), r.name());
    }
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(tags="Departments", summary="Rename a department",
            description="Changes the display name and preserves the code and activation status.")
    @PutMapping("/admin/departments/{id}") @SecurityRequirement(name="bearerAuth")
    Department.View rename(@PathVariable long id,@Valid @RequestBody Rename r) {
        return departments.rename(id, r.name());
    }
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(tags="Departments", summary="Activate or deactivate a department",
            description="Deactivation hides the department from public listings and new selections. Existing student and job assignments are retained.")
    @PatchMapping("/admin/departments/{id}/active") @SecurityRequirement(name="bearerAuth")
    Department.View activate(@PathVariable long id,@Valid @RequestBody Active r) {
        return departments.setActive(id, r.active());
    }
    @PreAuthorize("hasRole('STUDENT')")
    @Operation(tags="Student profiles", summary="Read my student profile",
            description="Returns the signed-in student’s profile, completeness and academic verification status.")
    @GetMapping("/students/me") @SecurityRequirement(name="bearerAuth")
    StudentProfile.View me(@AuthenticationPrincipal User user) {
        return profiles.me(user);
    }
    @PreAuthorize("hasRole('STUDENT')")
    @Operation(tags="Student profiles", summary="Replace my editable profile fields",
            description="Omitted fields are cleared. Incomplete profiles can be saved. "
                    + "Keep an existing inactive department or select an active one. "
                    + "Changes to department, degree, graduation year, CGPA, either percentage or backlogs "
                    + "clear verification and its audit fields. Phone and skills edits preserve verification.")
    @PutMapping("/students/me") @SecurityRequirement(name="bearerAuth")
    StudentProfile.View update(@AuthenticationPrincipal User user,@Valid @RequestBody StudentProfile.Fields f) {
        return profiles.update(user, f);
    }
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(tags="Student profiles", summary="Verify or revoke academic information",
            description="Use the student profile ID. Verification records the administrator account ID and UTC time. Revocation clears both fields.")
    @PatchMapping("/admin/students/{id}/verification") @SecurityRequirement(name="bearerAuth")
    StudentProfile.View verify(@Parameter(description="Student profile ID") @PathVariable long id,@AuthenticationPrincipal User admin,@Valid @RequestBody Verify r) {
        return profiles.verify(id, admin, r.academicVerified());
    }
}
