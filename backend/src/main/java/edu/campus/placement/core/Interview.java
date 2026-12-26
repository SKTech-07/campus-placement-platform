package edu.campus.placement.core;

import edu.campus.placement.common.ApiFailure;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.http.HttpStatus;

@Entity @Table(name="interviews")
class Interview extends Audited {
    enum Mode { ONLINE, OFFLINE }
    enum Status { SCHEDULED, COMPLETED, CANCELLED, NO_SHOW }

    long applicationId,createdBy;
    short roundNumber,durationMinutes;
    String roundName,meetingLink,venue;
    @Column(columnDefinition="datetime(3)") Instant scheduledAt;
    @Enumerated(EnumType.STRING) @Column(columnDefinition="varchar(10)") Mode mode;
    @Enumerated(EnumType.STRING) @Column(columnDefinition="varchar(20)") Status status=Status.SCHEDULED;

    @Schema(name="InterviewForm")
    record Form(@NotBlank @Size(max=100) String roundName,
                @NotBlank @Schema(format="date-time",description="Future ISO-8601 UTC instant ending in Z") String scheduledAt,
                @Min(15) @Max(480) @Digits(integer=3,fraction=0) @Schema(type="integer",defaultValue="60") BigDecimal durationMinutes,
                @NotNull Mode mode,
                @Size(max=500) @Schema(description="Required only for ONLINE, otherwise null") String meetingLink,
                @Size(max=255) @Schema(description="Required only for OFFLINE, otherwise null") String venue) {
        Instant start(Clock clock) {
            Instant time;
            try {
                if (!scheduledAt.endsWith("Z")) throw ApiFailure.invalid("scheduledAt","Use a UTC instant ending in Z");
                time=Instant.parse(scheduledAt).truncatedTo(ChronoUnit.MILLIS);
            } catch (DateTimeException invalid) {
                throw ApiFailure.invalid("scheduledAt","Use an ISO-8601 UTC instant");
            }
            if (!time.isAfter(clock.instant()) || time.atZone(ZoneOffset.UTC).getYear()>9999)
                throw ApiFailure.invalid("scheduledAt","Choose a future start time within the supported date range");
            if (mode==Mode.ONLINE && (meetingLink==null || meetingLink.isBlank() || venue!=null))
                throw ApiFailure.invalid("meetingLink","Online interviews require a meeting link and no venue");
            if (mode==Mode.OFFLINE && (venue==null || venue.isBlank() || meetingLink!=null))
                throw ApiFailure.invalid("venue","Offline interviews require a venue and no meeting link");
            return time;
        }

        short minutes() { return durationMinutes==null?60:durationMinutes.shortValueExact(); }
    }

    @Schema(name="InterviewView")
    record View(long id,long applicationId,int roundNumber,String roundName,Instant scheduledAt,
                int durationMinutes,Mode mode,String meetingLink,String venue,Status status) {}

    View view() {
        return new View(id,applicationId,roundNumber,roundName,scheduledAt,durationMinutes,mode,meetingLink,venue,status);
    }

    void requireScheduled() {
        if (status!=Status.SCHEDULED) throw invalidTransition();
    }

    static ApiFailure invalidTransition() {
        return new ApiFailure(HttpStatus.CONFLICT,"INVALID_STATUS_TRANSITION","Interview operation not allowed in the current state");
    }
}

interface Interviews extends JpaRepository<Interview,Long> {
    interface Target {
        long getApplicationId();
        long getStudentId();
        long getJobId();
    }

    String OWNED="""
            select a.id as applicationId,a.studentId as studentId,a.jobId as jobId
            from Application a join Job j on j.id=a.jobId join Company c on c.id=j.companyId
            where c.recruiterUserId=:user and
            """;

    @Query(OWNED+" a.id=:id")
    Optional<Target> application(long id,long user);

    @Query(OWNED+" a.id=(select i.applicationId from Interview i where i.id=:id)")
    Optional<Target> interview(long id,long user);

    @Query("select coalesce(max(i.roundNumber),0) from Interview i where i.applicationId=:application")
    int highestRound(long application);

    @Query(value="""
            SELECT COUNT(*) FROM interviews i JOIN applications a ON a.id=i.application_id
            WHERE a.student_id=:student AND i.status='SCHEDULED' AND (:excluded IS NULL OR i.id<>:excluded)
              AND i.scheduled_at < :finish AND TIMESTAMPADD(MINUTE,i.duration_minutes,i.scheduled_at) > :start
            """,nativeQuery=true)
    long clashes(long student,Long excluded,Instant start,Instant finish);

    Optional<Interview> findByIdAndApplicationId(long id,long application);

    @Query("""
            select i from Interview i join Application a on a.id=i.applicationId
            join StudentProfile p on p.id=a.studentId where p.userId=:user
            """)
    Page<Interview> forStudent(long user,Pageable pageable);

    @Query("""
            select i from Interview i join Application a on a.id=i.applicationId
            join Job j on j.id=a.jobId join Company c on c.id=j.companyId where c.recruiterUserId=:user
            """)
    Page<Interview> forRecruiter(long user,Pageable pageable);
}
