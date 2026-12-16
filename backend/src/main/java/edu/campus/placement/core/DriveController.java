package edu.campus.placement.core;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api") @SecurityRequirement(name="bearerAuth")
class DriveController {
    private final Drives drives;
    private final Clock clock;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;
    DriveController(Drives drives,Clock clock,JdbcTemplate jdbc,ApplicationEventPublisher events) {
        this.drives=drives; this.clock=clock; this.jdbc=jdbc; this.events=events;
    }
    @Schema(name="DriveChange")
    record Change(@NotNull Drive.Status status) {}
    record Closed(long id) {}
    record JobSummary(long id,String title,String status) {}
    @Schema(name="DriveDetails")
    record Details(@JsonUnwrapped Drive.View drive,List<JobSummary> jobs) {}
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/drives/{id}") Details details(@PathVariable long id) {
        var d=drives.findById(id).orElseThrow(ProfileController::missing);
        return new Details(d.view(clock),jdbc.query("SELECT id,title,status FROM job_postings WHERE drive_id=? ORDER BY id",
                (r,n)->new JobSummary(r.getLong(1),r.getString(2),r.getString(3)),id));
    }
    @PreAuthorize("hasAnyRole('STUDENT','RECRUITER')")
    @GetMapping("/drives") Pages<Drive.View> active(@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="startDate,asc") String sort) {
        return list(Drive.Status.ACTIVE,page,size,sort);
    }
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/drives") Pages<Drive.View> list(@RequestParam(required=false) Drive.Status status,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="id,asc") String sort) {
        var p=Pages.request(page,size,sort,"id","name","startDate","endDate","status");
        return Pages.of((status==null?drives.findAll(p):drives.findByStatus(status,p)).map(d->d.view(clock)));
    }
    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/admin/drives") @ResponseStatus(HttpStatus.CREATED)
    Drive.View create(@AuthenticationPrincipal User admin,@Valid @RequestBody Drive.Form f) {
        var d=new Drive(); d.apply(f); d.createdBy=admin.id(); return drives.save(d).view(clock);
    }
    @PreAuthorize("hasRole('ADMIN')")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    @PutMapping("/admin/drives/{id}") @Transactional
    Drive.View edit(@PathVariable long id,@Valid @RequestBody Drive.Form f) {
        var d=drives.lock(id).orElseThrow(ProfileController::missing);
        if (f.endDate().isBefore(d.endDate) && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM job_postings WHERE drive_id=? AND application_deadline>=?)",
                Boolean.class,id,Timestamp.from(Drive.endExclusive(f.endDate())))))
            throw new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY,"DEADLINE_OUTSIDE_DRIVE","An attached job exceeds the new end date");
        d.apply(f); return d.view(clock);
    }
    @PreAuthorize("hasRole('ADMIN')")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    @PatchMapping("/admin/drives/{id}/status") @Transactional
    Drive.View change(@PathVariable long id,@Valid @RequestBody Change c) {
        var d=drives.lock(id).orElseThrow(ProfileController::missing);
        if (d.status==Drive.Status.ACTIVE && c.status==Drive.Status.CLOSED) {
            jdbc.update("UPDATE job_postings SET status='CLOSED',updated_at=? WHERE drive_id=? AND status='PUBLISHED' ORDER BY id",
                    Timestamp.from(clock.instant()),id);
            events.publishEvent(new Closed(id));
        } else if (!(d.status==Drive.Status.DRAFT && c.status==Drive.Status.ACTIVE))
            throw new ApiFailure(HttpStatus.CONFLICT,"INVALID_STATUS_TRANSITION","Invalid drive status transition");
        d.status=c.status; return d.view(clock);
    }
}
