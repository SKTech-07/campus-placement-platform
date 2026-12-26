package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@SecurityRequirement(name="bearerAuth")
@Tag(name="Interviews")
class InterviewController {
    record InterviewStatusChange(@NotNull Interview.Status status) {}

    private final InterviewService service;

    InterviewController(InterviewService service) { this.service=service; }

    @PostMapping("/recruiters/applications/{id}/interviews")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary="Schedule the next interview round",
            description="Own job only. Application must be SHORTLISTED or INTERVIEW_SCHEDULED. The server assigns the round. Back-to-back interviews are allowed.")
    Interview.View schedule(@AuthenticationPrincipal User user,@PathVariable long id,@Valid @RequestBody Interview.Form form) {
        return service.schedule(user,id,form);
    }

    @PutMapping("/recruiters/interviews/{id}")
    @Operation(summary="Edit or reschedule a scheduled interview",description="Replace the details without changing the round number.")
    Interview.View edit(@AuthenticationPrincipal User user,@PathVariable long id,@Valid @RequestBody Interview.Form form) {
        return service.edit(user,id,form);
    }

    @PatchMapping("/recruiters/interviews/{id}/status")
    @Operation(summary="Finish a scheduled interview",description="COMPLETED, CANCELLED and NO_SHOW are final. Cancellation leaves the application status unchanged.")
    Interview.View status(@AuthenticationPrincipal User user,@PathVariable long id,@Valid @RequestBody InterviewStatusChange form) {
        return service.status(user,id,form.status());
    }

    @GetMapping("/recruiters/interviews")
    @Operation(summary="List interviews for my jobs, soonest first")
    Pages<Interview.View> recruiter(@AuthenticationPrincipal User user,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="scheduledAt,asc") String sort) {
        return service.recruiter(user,page,size,sort);
    }

    @GetMapping("/students/interviews")
    @Operation(summary="List my interviews, soonest first")
    Pages<Interview.View> student(@AuthenticationPrincipal User user,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="scheduledAt,asc") String sort) {
        return service.student(user,page,size,sort);
    }
}
