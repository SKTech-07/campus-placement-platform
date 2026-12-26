package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static edu.campus.placement.core.Application.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("m8")
class ApplicationRulesTest {
    static Stream<Arguments> pairs() {
        return Arrays.stream(values()).flatMap(from -> Arrays.stream(values()).map(to -> Arguments.of(from,to)));
    }

    @ParameterizedTest @MethodSource("pairs")
    void everyStatusPair(Application.Status from, Application.Status to) {
        var recruiter=Map.of(APPLIED,Set.of(UNDER_REVIEW,SHORTLISTED,REJECTED),
                UNDER_REVIEW,Set.of(SHORTLISTED,REJECTED), SHORTLISTED,Set.of(REJECTED),
                INTERVIEW_SCHEDULED,Set.of(SELECTED,NOT_SELECTED));
        boolean open=Set.of(APPLIED,UNDER_REVIEW,SHORTLISTED,INTERVIEW_SCHEDULED).contains(from);
        for (var actor:Application.Action.values()) {
            boolean allowed=switch (actor) {
                case RECRUITER -> recruiter.getOrDefault(from,Set.of()).contains(to);
                case WITHDRAW -> open && to==WITHDRAWN;
                case FIRST_INTERVIEW -> from==SHORTLISTED && to==INTERVIEW_SCHEDULED;
                case CANCEL_JOB -> open && to==REJECTED;
            };
            var row=new Application();
            row.status=from;
            if (allowed) {
                row.transition(to,actor);
                assertEquals(to,row.status);
            } else {
                var error=assertThrows(ApiFailure.class,()->row.transition(to,actor));
                assertEquals("INVALID_STATUS_TRANSITION",error.code);
                assertEquals(409,error.status.value());
                assertEquals(from,row.status);
            }
        }
    }

    @Test void deadlineIsExclusiveAtFixedInstant() {
        Clock clock=Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"),ZoneOffset.UTC);
        var jobs=mock(Jobs.class);
        var profiles=mock(Profiles.class);
        var job=new Job();
        job.status=Job.Status.PUBLISHED;
        when(jobs.share(42L)).thenReturn(Optional.of(job));
        var service=new ApplicationService(jobs,profiles,mock(Resumes.class),mock(Applications.class),
                new EligibilityService(),mock(ApplicationHistory.class),mock(NotificationService.class),clock);
        for (int offset:List.of(0,-1)) {
            job.applicationDeadline=clock.instant().plusMillis(offset);
            var failure=assertThrows(ApiFailure.class,()->service.apply(new User(1,"","","STUDENT",false),42,null));
            assertEquals("DEADLINE_PASSED",failure.code);
        }
        verifyNoInteractions(profiles);
    }
}
