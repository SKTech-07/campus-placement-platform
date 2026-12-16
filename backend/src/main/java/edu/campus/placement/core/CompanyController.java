package edu.campus.placement.core;

import org.springframework.resilience.annotation.Retryable;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Clock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api") @SecurityRequirement(name="bearerAuth")
class CompanyController {
    private final Companies companies;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    CompanyController(Companies companies,Clock clock,ApplicationEventPublisher events) {
        this.companies=companies; this.clock=clock; this.events=events;
    }
    record Decision(@NotNull Company.Status status,@Size(max=500) String reason) {}
    record Reviewed(long companyId,long recruiterId,Company.Status decision) {}

    @PreAuthorize("hasRole('RECRUITER')")
    @PostMapping("/recruiters/companies") @ResponseStatus(HttpStatus.CREATED)
    Company.View register(@AuthenticationPrincipal User user,@Valid @RequestBody Company.Form form) {
        var c=new Company(); c.recruiterUserId=user.id(); c.edit(form); return companies.saveAndFlush(c).view();
    }
    private Company own(User user) { return companies.findByRecruiterUserId(user.id()).orElseThrow(ProfileController::missing); }
    @PreAuthorize("hasRole('RECRUITER')")
    @GetMapping("/recruiters/companies/me")
    Company.View ownCompany(@AuthenticationPrincipal User user) { return own(user).view(); }
    @PreAuthorize("hasRole('RECRUITER')")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    @PutMapping("/recruiters/companies/me") @Transactional
    Company.View update(@AuthenticationPrincipal User user,@Valid @RequestBody Company.Form form) {
        var c=companies.lockCompany(companies.findIdByOwner(user.id()).orElseThrow(ProfileController::missing)).orElseThrow();
        c.edit(form); return c.view();
    }
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/companies")
    Pages<Company.View> list(@RequestParam(required=false) Company.Status approvalStatus,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="id,asc") String sort) {
        var p=Pages.request(page,size,sort,"id","companyName","approvalStatus","createdAt");
        return Pages.of((approvalStatus==null?companies.findAll(p):companies.findByApprovalStatus(approvalStatus,p)).map(Company::view));
    }
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/companies/{id}")
    Company.View details(@PathVariable long id) { return companies.findById(id).orElseThrow(ProfileController::missing).view(); }
    @PreAuthorize("hasRole('ADMIN')")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    @PatchMapping("/admin/companies/{id}/approval") @Transactional
    Company.View review(@PathVariable long id,@AuthenticationPrincipal User admin,@Valid @RequestBody Decision decision) {
        var c=companies.lockCompany(id).orElseThrow(ProfileController::missing);
        if (decision.status==Company.Status.PENDING || c.approvalStatus!=Company.Status.PENDING)
            throw new ApiFailure(HttpStatus.CONFLICT,"INVALID_STATUS_TRANSITION","Review a pending company");
        if (decision.status==Company.Status.REJECTED && (decision.reason==null || decision.reason.isBlank()))
            throw ApiFailure.invalid("reason","A rejection reason is required");
        c.approvalStatus=decision.status; c.rejectionReason=decision.status==Company.Status.REJECTED?decision.reason.strip():null;
        c.reviewedBy=admin.id(); c.reviewedAt=clock.instant();
        events.publishEvent(new Reviewed(id,c.recruiterUserId,c.approvalStatus));
        return c.view();
    }
}
