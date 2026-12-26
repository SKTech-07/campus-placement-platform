package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@SecurityRequirement(name="bearerAuth")
@Tag(name="Applications")
class ApplicationController {
    record Submission(Long resumeId) {}
    record Decision(@NotNull Application.Status status,@Size(max=500) String note) {}

    private final ApplicationService service;
    private final ApplicationQueries queries;

    ApplicationController(ApplicationService service,ApplicationQueries queries) {
        this.service=service;
        this.queries=queries;
    }

    @PostMapping("/students/jobs/{id}/applications")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary="Apply to a published job",description="Omit resumeId to use your default resume. Eligibility is checked again on submission.")
    Application.View apply(@AuthenticationPrincipal User user,@PathVariable long id,
                           @RequestBody(required=false) Submission form) {
        return service.apply(user,id,form==null?null:form.resumeId());
    }

    @GetMapping("/students/applications")
    @Operation(summary="List my applications")
    Pages<Application.View> mine(@AuthenticationPrincipal User user,@RequestParam(required=false) Application.Status status,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size,
            @RequestParam(defaultValue="appliedAt,desc") String sort) {
        return queries.mine(user,status,page,size,sort);
    }

    @GetMapping("/students/applications/{id}")
    @Operation(summary="Read my application, status history and interviews")
    ApplicationQueries.StudentDetail studentDetail(@AuthenticationPrincipal User user,@PathVariable long id) {
        return queries.studentDetail(user,id);
    }

    @PostMapping("/students/applications/{id}/withdraw")
    @Operation(summary="Withdraw an open application",description="Cancels scheduled interviews. Withdrawal is final.")
    Application.View withdraw(@AuthenticationPrincipal User user,@PathVariable long id) {
        return service.withdraw(user,id);
    }

    @GetMapping("/recruiters/jobs/{id}/applications")
    @Operation(summary="List applicants for a job owned by my company")
    Pages<ApplicationQueries.Applicant> applicants(@AuthenticationPrincipal User user,@PathVariable long id,
            @RequestParam(required=false) Application.Status status,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="appliedAt,desc") String sort) {
        return queries.applicants(user,id,status,page,size,sort);
    }

    @GetMapping("/recruiters/applications/{id}")
    @Operation(summary="View one applicant",description="The resumeId identifies only the submitted resume for the download endpoint.")
    ApplicationQueries.RecruiterDetail recruiterDetail(@AuthenticationPrincipal User user,@PathVariable long id) {
        return queries.recruiterDetail(user,id);
    }

    @PatchMapping("/recruiters/applications/{id}/status")
    @Operation(summary="Record a recruiter decision",description="Interview scheduling and withdrawal cannot be set here. The optional note is visible in the application history.")
    Application.View change(@AuthenticationPrincipal User user,@PathVariable long id,@Valid @RequestBody Decision form) {
        return service.change(user,id,form.status(),form.note());
    }
}
