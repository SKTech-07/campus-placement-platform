package edu.campus.placement.core;

import org.springframework.transaction.annotation.Isolation;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/recruiters/jobs") @SecurityRequirement(name="bearerAuth")
@Transactional(isolation=Isolation.READ_COMMITTED)
class JobController {
    private final Jobs jobs;
    private final Companies companies;
    private final Drives drives;
    private final Departments departments;
    private final Clock clock;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    JobController(Jobs jobs,Companies companies,Drives drives,Departments departments,Clock clock,JdbcTemplate jdbc,ApplicationEventPublisher events) {
        this.jobs=jobs; this.companies=companies; this.drives=drives; this.departments=departments;
        this.clock=clock; this.jdbc=jdbc; this.events=events;
    }
    static ApiFailure conflict(String message) { return new ApiFailure(HttpStatus.CONFLICT,"INVALID_STATUS_TRANSITION",message); }
    private static ApiFailure rule(String code,String message) { return new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY,code,message); }
    private long owner(User user) { return companies.findIdByOwner(user.id()).orElseThrow(ProfileController::missing); }
    private Drive drive(Long id) { return id==null?null:drives.share(id).orElseThrow(ProfileController::missing); }
    private void checkDrive(Drive drive,Instant deadline) {
        if (drive==null) return;
        if (drive.status!=Drive.Status.ACTIVE) throw rule("DRIVE_NOT_ACTIVE","Drive must be active");
        if (!deadline.isBefore(Drive.endExclusive(drive.endDate))) throw rule("DEADLINE_OUTSIDE_DRIVE","Deadline exceeds the drive end date");
    }
    private void edit(Job job,Job.Form form,Drive attached,boolean applications) {
        checkDrive(attached,form.applicationDeadline());
        var added=new HashSet<>(form.departments());
        added.removeAll(job.eligibleDepartmentIds);
        if (!added.isEmpty()) {
            var selected=departments.findAllById(added);
            if (selected.size()!=added.size() || selected.stream().anyMatch(d->!d.active))
                throw ApiFailure.invalid("eligibleDepartmentIds","Select active departments");
        }
        job.edit(form,applications,clock.instant());
    }
    @PreAuthorize("hasRole('RECRUITER')")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    Job.View create(@AuthenticationPrincipal User user,@Valid @RequestBody Job.Form form) {
        var job=new Job(); job.companyId=owner(user); edit(job,form,drive(form.driveId()),false); return jobs.save(job).view();
    }
    @PreAuthorize("hasRole('RECRUITER')")
    @GetMapping Pages<Job.View> list(@AuthenticationPrincipal User user,@RequestParam(required=false) Job.Status status,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="id,desc") String sort) {
        var p=Pages.request(page,size,sort,"id","applicationDeadline","createdAt","title","status");
        long company=owner(user);
        return Pages.of((status==null?jobs.findByCompanyId(company,p):jobs.findByCompanyIdAndStatus(company,status,p)).map(Job::view));
    }
    @Schema(name="JobDetail")
    record Detail(@JsonUnwrapped Job.View job,long applicationCount) {}
    private long applications(long id) { return jdbc.queryForObject("SELECT COUNT(*) FROM applications WHERE job_id=?",Long.class,id); }
    @PreAuthorize("hasRole('RECRUITER')")
    @GetMapping("/{id}") Detail details(@AuthenticationPrincipal User user,@PathVariable long id) {
        var job=jobs.findByIdAndCompanyId(id,owner(user)).orElseThrow(ProfileController::missing);
        return new Detail(job.view(),applications(id));
    }
    @PreAuthorize("hasRole('RECRUITER')")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    @PutMapping("/{id}") Job.View update(@AuthenticationPrincipal User user,@PathVariable long id,@Valid @RequestBody Job.Form form) {
        long company=owner(user);
        var attached=drive(form.driveId());
        var job=jobs.lock(id,company).orElseThrow(ProfileController::missing);
        edit(job,form,attached,applications(id)>0);
        return job.view();
    }
    @Schema(name="JobChange")
    record Change(@NotNull Job.Status status) {}
    record Changed(long id,Job.Status status) {}
    @PreAuthorize("hasRole('RECRUITER')")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    @PatchMapping("/{id}/status") Job.View change(@AuthenticationPrincipal User user,@PathVariable long id,@Valid @RequestBody Change change) {
        var company=companies.lockCompany(owner(user)).orElseThrow(ProfileController::missing);
        Long driveId=jobs.drive(id,company.id).orElse(null);
        var attached=drive(driveId);
        var job=jobs.lock(id,company.id).orElseThrow(ProfileController::missing);
        if (!Objects.equals(driveId,job.driveId)) throw new ApiFailure(HttpStatus.CONFLICT,"CONCURRENT_MODIFICATION","Retry with the current drive");
        var next=change.status();
        if (job.status==Job.Status.DRAFT && next==Job.Status.PUBLISHED) {
            if (company.approvalStatus!=Company.Status.APPROVED) throw rule("COMPANY_NOT_APPROVED","Company approval is required");
            if (!job.applicationDeadline.isAfter(clock.instant())) throw rule("DEADLINE_PASSED","Deadline has passed");
            checkDrive(attached,job.applicationDeadline);
            job.publishedAt=clock.instant();
        } else if (next==Job.Status.CANCELLED && (job.status==Job.Status.DRAFT || job.status==Job.Status.PUBLISHED)) {
            if (job.status==Job.Status.PUBLISHED) cancelApplications(id);
        } else if (!(job.status==Job.Status.PUBLISHED && next==Job.Status.CLOSED)) throw conflict("Invalid job status transition");
        job.status=next; events.publishEvent(new Changed(id,next)); return job.view();
    }
    private void cancelApplications(long job) {
        var now=Timestamp.from(clock.instant());
        jdbc.query("SELECT id,status FROM applications WHERE job_id=? AND status IN ('APPLIED','UNDER_REVIEW','SHORTLISTED','INTERVIEW_SCHEDULED') ORDER BY id FOR UPDATE",
                (r,n)->Map.entry(r.getLong(1),r.getString(2)),job).forEach(row->{
            jdbc.update("INSERT INTO application_status_history(application_id,from_status,to_status,note,changed_at) VALUES(?,?,'REJECTED','JOB_CANCELLED',?)",
                    row.getKey(),row.getValue(),now);
            jdbc.update("UPDATE applications SET status='REJECTED',version=version+1,updated_at=? WHERE id=?",now,row.getKey());
            jdbc.update("UPDATE interviews SET status='CANCELLED',updated_at=? WHERE application_id=? AND status='SCHEDULED'",now,row.getKey());
        });
    }
}
