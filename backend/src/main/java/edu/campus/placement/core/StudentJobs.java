package edu.campus.placement.core;

import org.springframework.security.access.prepost.PreAuthorize;
import edu.campus.placement.auth.AuthService.User;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.persistence.criteria.*;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Locale;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/students/jobs") @SecurityRequirement(name="bearerAuth")
@Transactional(readOnly=true)
class StudentJobs {
    private final Jobs jobs;
    private final Profiles profiles;
    private final Clock clock;
    private final EligibilityService eligibility;
    StudentJobs(Jobs jobs,Profiles profiles,Clock clock,EligibilityService eligibility) {
        this.jobs=jobs; this.profiles=profiles; this.clock=clock; this.eligibility=eligibility;
    }
    @PreAuthorize("hasRole('STUDENT')")
    @GetMapping("/{id}/eligibility")
    EligibilityService.Result preview(@AuthenticationPrincipal User user,@PathVariable long id) {
        return eligibility.evaluate(profiles.findByUserId(user.id()).orElseThrow(ProfileController::missing),open(id));
    }

    private Job open(long id) {
        return jobs.findById(id).filter(j->j.status==Job.Status.PUBLISHED && j.applicationDeadline.isAfter(clock.instant()))
                .orElseThrow(ProfileController::missing);
    }
    @PreAuthorize("hasRole('STUDENT')")
    @GetMapping("/{id}") Job.View details(@PathVariable long id) { return open(id).view(); }

    @PreAuthorize("hasRole('STUDENT')")
    @GetMapping Pages<Job.View> list(@AuthenticationPrincipal User user,@RequestParam(defaultValue="") String q,
            @RequestParam(required=false) Job.Employment employmentType,@RequestParam(required=false) Long driveId,
            @RequestParam(defaultValue="false") boolean eligibleOnly,@RequestParam(defaultValue="0") int page,
            @RequestParam(defaultValue="20") int size,@RequestParam(defaultValue="applicationDeadline,asc") String sort) {
        var p=Pages.request(page,size,sort,"id","applicationDeadline","title","publishedAt");
        StudentProfile student=eligibleOnly?profiles.findByUserId(user.id()).orElseThrow(ProfileController::missing):null;
        Instant now=clock.instant();
        Specification<Job> filter=(job,query,cb)->{
            var conditions=new ArrayList<Predicate>();
            conditions.add(cb.equal(job.get("status"),Job.Status.PUBLISHED));
            conditions.add(cb.greaterThan(job.get("applicationDeadline"),now));
            if (employmentType!=null) conditions.add(cb.equal(job.get("employmentType"),employmentType));
            if (driveId!=null) conditions.add(cb.equal(job.get("driveId"),driveId));
            if (!q.isBlank()) {
                String needle=q.strip().toLowerCase(Locale.ROOT);
                var company=query.subquery(Long.class);
                var c=company.from(Company.class);
                company.select(c.get("id")).where(cb.gt(cb.locate(cb.lower(c.get("companyName")),needle),0));
                conditions.add(cb.or(cb.gt(cb.locate(cb.lower(job.get("title")),needle),0),
                        cb.gt(cb.locate(cb.lower(job.get("jobRole")),needle),0),job.get("companyId").in(company)));
            }
            return cb.and(conditions.toArray(Predicate[]::new));
        };
        if (student==null) return Pages.of(jobs.findAll(filter,p).map(Job::view));
        var content=new ArrayList<Job.View>();
        long total=0;
        var batch=org.springframework.data.domain.PageRequest.of(0,100,p.getSort());
        while (true) {
            var candidates=jobs.findAll(filter,batch);
            for (var candidate:candidates) {
                if (eligibility.evaluate(student,candidate).eligible()) {
                    if (total>=p.getOffset() && content.size()<size) content.add(candidate.view());
                    total++;
                }
            }
            if (!candidates.hasNext()) break;
            batch=batch.next();
        }
        return new Pages<>(content,page,size,total,(int)Math.ceilDiv(total,size));
    }
}
