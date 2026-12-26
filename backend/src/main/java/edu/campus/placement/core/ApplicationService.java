package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import java.sql.SQLException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import static edu.campus.placement.core.Application.Status.*;

@Service
@Transactional
class ApplicationService {
    private final Jobs jobs;
    private final Profiles profiles;
    private final Resumes resumes;
    private final Applications applications;
    private final EligibilityService eligibility;
    private final ApplicationHistory history;
    private final NotificationService notifications;
    private final Clock clock;

    ApplicationService(Jobs jobs,Profiles profiles,Resumes resumes,Applications applications,
                       EligibilityService eligibility,ApplicationHistory history,NotificationService notifications,Clock clock) {
        this.jobs=jobs;
        this.profiles=profiles;
        this.resumes=resumes;
        this.applications=applications;
        this.eligibility=eligibility;
        this.history=history;
        this.notifications=notifications;
        this.clock=clock;
    }

    @PreAuthorize("hasRole('STUDENT') and #user == principal")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    public Application.View apply(User user,long jobId,Long resumeId) {
        var job=jobs.share(jobId).orElseThrow(ProfileController::missing);
        if (job.status!=Job.Status.PUBLISHED) throw rule("JOB_NOT_OPEN","The job is not open");
        if (!clock.instant().isBefore(job.applicationDeadline)) throw rule("DEADLINE_PASSED","The application deadline has passed");
        var student=profiles.lockOwn(user.id()).orElseThrow(ProfileController::missing);
        if (!student.missing().isEmpty()) throw rule("PROFILE_INCOMPLETE","Complete your student profile");
        if (!eligibility.evaluate(student,job).eligible()) throw rule("NOT_ELIGIBLE","The eligibility criteria are not met");
        var resume=resumeId==null
                ? resumes.findByStudentIdAndIsDefaultTrue(student.id).orElseThrow(()->rule("NO_RESUME","Upload a resume first"))
                : resumes.findByIdAndStudentId(resumeId,student.id).orElseThrow(ProfileController::missing);
        if (applications.existsByStudentIdAndJobId(student.id,jobId)) throw duplicate();
        var now=clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (!now.isBefore(job.applicationDeadline)) throw rule("DEADLINE_PASSED","The application deadline has passed");
        var app=new Application(student,job,resume,now);
        try {
            applications.saveAndFlush(app);
        } catch (DataIntegrityViolationException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql && sql.getErrorCode()==1062) throw duplicate();
            throw failure;
        }
        history.append(app,null,user.id(),null,now);
        notifications.submitted(app,user.id(),applications.recruiter(jobId));
        return app.view();
    }

    @PreAuthorize("hasRole('STUDENT') and #user == principal")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    public Application.View withdraw(User user,long id) {
        var app=lockCurrent(id,applications.studentVersion(id,user.id()));
        var from=app.status;
        app.transition(WITHDRAWN,Application.Action.WITHDRAW);
        var now=clock.instant();
        history.cancelScheduled(List.of(id),now);
        history.append(app,from,user.id(),null,now);
        notifications.withdrawn(app,applications.recruiter(app.jobId));
        return app.view();
    }

    @PreAuthorize("hasRole('RECRUITER') and #user == principal")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    public Application.View change(User user,long id,Application.Status status,String note) {
        var app=lockCurrent(id,applications.recruiterVersion(id,user.id()));
        var from=app.status;
        if (from==INTERVIEW_SCHEDULED && (status==SELECTED || status==NOT_SELECTED) && !history.scheduled(id).isEmpty())
            throw new ApiFailure(HttpStatus.CONFLICT,"OPEN_INTERVIEWS","Scheduled interviews remain");
        app.transition(status,Application.Action.RECRUITER);
        history.append(app,from,user.id(),note,clock.instant());
        notifications.statusChanged(app,applications.studentUser(app.studentId));
        return app.view();
    }

    // Observe only the version before waiting: a managed entity here could mask the latest locked row.
    private Application lockCurrent(long id,Optional<Long> observed) {
        long expected=observed.orElseThrow(ProfileController::missing);
        var app=applications.lock(id).orElseThrow(ProfileController::missing);
        if (app.version!=expected)
            throw new ApiFailure(HttpStatus.CONFLICT,"CONCURRENT_MODIFICATION","Reload the application and try again");
        return app;
    }

    // The scheduling transaction calls this only for round one, with the profile and application locked.
    @Transactional(propagation=Propagation.MANDATORY)
    void firstInterviewScheduled(Application app) {
        var from=app.status;
        app.transition(INTERVIEW_SCHEDULED,Application.Action.FIRST_INTERVIEW);
        history.append(app,from,null,null,clock.instant());
        notifications.statusChanged(app,applications.studentUser(app.studentId));
    }

    // Called with the job write lock held. Acquire all application locks before touching interviews.
    @Transactional(propagation=Propagation.MANDATORY)
    void cancelApplications(Job job) {
        var statuses=Arrays.stream(Application.Status.values()).filter(Application.Status::open).toList();
        var open=new LinkedHashMap<Application,Long>();
        for (var candidate:applications.candidates(job.id,statuses)) {
            var app=applications.lock(candidate.getId()).orElseThrow(ProfileController::missing);
            if (app.status.open()) open.put(app,candidate.getRecipient());
        }
        if (open.isEmpty()) return;
        var now=clock.instant();
        var cancelled=history.cancelScheduled(open.keySet().stream().map(app->app.id).toList(),now);
        open.forEach((app,student)->{
            var from=app.status;
            app.transition(REJECTED,Application.Action.CANCEL_JOB);
            history.append(app,from,null,"JOB_CANCELLED",now);
            notifications.statusChanged(app,student);
            notifications.cancelled(job,student,cancelled.getOrDefault(app.id,List.of()));
        });
    }

    private static ApiFailure rule(String code,String message) {
        return new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY,code,message);
    }

    private static ApiFailure duplicate() {
        return new ApiFailure(HttpStatus.CONFLICT,"DUPLICATE_APPLICATION","Already applied to this job");
    }
}
