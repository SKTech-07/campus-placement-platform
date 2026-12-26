package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import java.sql.SQLException;
import java.time.*;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import static edu.campus.placement.core.NotificationService.Type.*;

@Service
// After waiting for the profile lock, MAX and clash reads must see the previous lock holder's commit.
@Transactional(isolation=Isolation.READ_COMMITTED)
class InterviewService {
    private final Interviews interviews;
    private final Profiles profiles;
    private final Applications applications;
    private final ApplicationService transitions;
    private final NotificationService notifications;
    private final Clock clock;

    InterviewService(Interviews interviews,Profiles profiles,Applications applications,
                     ApplicationService transitions,NotificationService notifications,Clock clock) {
        this.interviews=interviews;
        this.profiles=profiles;
        this.applications=applications;
        this.transitions=transitions;
        this.notifications=notifications;
        this.clock=clock;
    }

    private record Locked(Application app,long recipient) {
        Interview scheduled(Interviews interviews,long id) {
            var interview=interviews.findByIdAndApplicationId(id,app.id).orElseThrow(ProfileController::missing);
            interview.requireScheduled();
            return interview;
        }
    }

    // Only scalar identifiers are read before locking, never a potentially stale managed application.
    private Locked lock(Optional<Interviews.Target> target) {
        var owned=target.orElseThrow(ProfileController::missing);
        var profile=profiles.lockProfile(owned.getStudentId()).orElseThrow(ProfileController::missing);
        var app=applications.lock(owned.getApplicationId()).orElseThrow(ProfileController::missing);
        if (app.studentId!=owned.getStudentId() || app.jobId!=owned.getJobId()) throw ProfileController.missing();
        if (app.status!=Application.Status.SHORTLISTED && app.status!=Application.Status.INTERVIEW_SCHEDULED)
            throw Interview.invalidTransition();
        return new Locked(app,profile.userId);
    }

    @PreAuthorize("hasRole('RECRUITER') and #user == principal")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    public Interview.View schedule(User user,long id,Interview.Form form) {
        var locked=lock(interviews.application(id,user.id()));
        var interview=new Interview();
        interview.applicationId=id;
        interview.createdBy=user.id();
        int round=interviews.highestRound(id)+1;
        if (round>Short.MAX_VALUE) throw conflict();
        interview.roundNumber=(short)round;
        assign(interview,form,locked.app.studentId);
        try {
            interviews.saveAndFlush(interview);
        } catch (DataIntegrityViolationException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql && sql.getErrorCode()==1062) throw conflict();
            throw failure;
        }
        if (round==1 && locked.app.status==Application.Status.SHORTLISTED)
            transitions.firstInterviewScheduled(locked.app);
        notifications.interview(INTERVIEW_SCHEDULED,locked.recipient,interview);
        return interview.view();
    }

    private static ApiFailure conflict() {
        return new ApiFailure(HttpStatus.CONFLICT,"CONCURRENT_MODIFICATION","Unable to assign the next interview round");
    }

    private void assign(Interview interview,Interview.Form form,long student) {
        var start=form.start(clock);
        var finish=start.plusSeconds(form.minutes()*60L);
        if (finish.atZone(ZoneOffset.UTC).getYear()>9999)
            throw ApiFailure.invalid("scheduledAt","Interview end is outside the supported date range");
        if (interviews.clashes(student,interview.id,start,finish)>0)
            throw new ApiFailure(HttpStatus.CONFLICT,"INTERVIEW_CLASH","The student has another scheduled interview at this time");
        interview.roundName=form.roundName();
        interview.scheduledAt=start;
        interview.durationMinutes=form.minutes();
        interview.mode=form.mode();
        interview.meetingLink=form.meetingLink();
        interview.venue=form.venue();
    }

    @PreAuthorize("hasRole('RECRUITER') and #user == principal")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    public Interview.View edit(User user,long id,Interview.Form form) {
        var locked=lock(interviews.interview(id,user.id()));
        var interview=locked.scheduled(interviews,id);
        var previous=interview.scheduledAt;
        assign(interview,form,locked.app.studentId);
        if (!previous.equals(interview.scheduledAt))
            notifications.interview(INTERVIEW_RESCHEDULED,locked.recipient,interview);
        return interview.view();
    }

    @PreAuthorize("hasRole('RECRUITER') and #user == principal")
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    public Interview.View status(User user,long id,Interview.Status status) {
        var locked=lock(interviews.interview(id,user.id()));
        var interview=locked.scheduled(interviews,id);
        if (status==Interview.Status.SCHEDULED) throw Interview.invalidTransition();
        interview.status=status;
        if (status==Interview.Status.CANCELLED)
            notifications.interview(INTERVIEW_CANCELLED,locked.recipient,interview);
        return interview.view();
    }

    @Transactional(readOnly=true)
    @PreAuthorize("hasRole('STUDENT') and #user == principal")
    public Pages<Interview.View> student(User user,int page,int size,String sort) {
        return Pages.of(interviews.forStudent(user.id(),Pages.request(page,size,sort,"scheduledAt","id")).map(Interview::view));
    }

    @Transactional(readOnly=true)
    @PreAuthorize("hasRole('RECRUITER') and #user == principal")
    public Pages<Interview.View> recruiter(User user,int page,int size,String sort) {
        return Pages.of(interviews.forRecruiter(user.id(),Pages.request(page,size,sort,"scheduledAt","id")).map(Interview::view));
    }
}
