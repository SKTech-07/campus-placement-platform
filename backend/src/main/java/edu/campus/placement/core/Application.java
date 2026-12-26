package edu.campus.placement.core;

import edu.campus.placement.common.ApiFailure;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.jpa.repository.Query;
import org.springframework.http.HttpStatus;

@Entity @Table(name="applications")
@EntityListeners(AuditingEntityListener.class)
class Application {
    enum Action { RECRUITER, WITHDRAW, FIRST_INTERVIEW, CANCEL_JOB }
    enum Status {
        APPLIED, UNDER_REVIEW, SHORTLISTED, REJECTED, INTERVIEW_SCHEDULED, SELECTED, NOT_SELECTED, WITHDRAWN;

        boolean open() {
            return this==APPLIED || this==UNDER_REVIEW || this==SHORTLISTED || this==INTERVIEW_SCHEDULED;
        }

        boolean recruiterMaySet(Status next) {
            return switch (this) {
                case APPLIED -> next==UNDER_REVIEW || next==SHORTLISTED || next==REJECTED;
                case UNDER_REVIEW -> next==SHORTLISTED || next==REJECTED;
                case SHORTLISTED -> next==REJECTED;
                case INTERVIEW_SCHEDULED -> next==SELECTED || next==NOT_SELECTED;
                default -> false;
            };
        }
    }

    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    long studentId,jobId,resumeId;
    @Enumerated(EnumType.STRING) @Column(columnDefinition="varchar(30)") Status status=Status.APPLIED;
    @Version long version;
    @Column(columnDefinition="datetime(3)",updatable=false) Instant appliedAt;
    @LastModifiedDate @Column(columnDefinition="datetime(3)") Instant updatedAt;

    protected Application() {}
    Application(StudentProfile student,Job job,Resume resume,Instant now) {
        studentId=student.id;
        jobId=job.id;
        resumeId=resume.id;
        appliedAt=now;
    }

    void transition(Status next,Action action) {
        boolean allowed=switch (action) {
            case RECRUITER -> status.recruiterMaySet(next);
            case WITHDRAW -> status.open() && next==Status.WITHDRAWN;
            case FIRST_INTERVIEW -> status==Status.SHORTLISTED && next==Status.INTERVIEW_SCHEDULED;
            case CANCEL_JOB -> status.open() && next==Status.REJECTED;
        };
        if (!allowed) throw new ApiFailure(HttpStatus.CONFLICT,"INVALID_STATUS_TRANSITION","Invalid application status change");
        status=next;
    }

    @io.swagger.v3.oas.annotations.media.Schema(name="ApplicationView")
    record View(long id,long jobId,long resumeId,Status status,Instant appliedAt) {}
    View view() { return new View(id,jobId,resumeId,status,appliedAt); }
}

interface Applications extends JpaRepository<Application,Long> {
    boolean existsByStudentIdAndJobId(long studentId,long jobId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Application a where a.id=:id")
    Optional<Application> lock(long id);

    @Query("""
            select a.version from Application a join Job j on j.id=a.jobId
            join Company c on c.id=j.companyId where a.id=:id and c.recruiterUserId=:user
            """)
    Optional<Long> recruiterVersion(long id,long user);

    @Query("""
            select a.version from Application a join StudentProfile p on p.id=a.studentId
            where a.id=:id and p.userId=:user
            """)
    Optional<Long> studentVersion(long id,long user);

    @Query("select c.recruiterUserId from Company c join Job j on j.companyId=c.id where j.id=:job")
    long recruiter(long job);

    @Query("select p.userId from StudentProfile p where p.id=:student")
    long studentUser(long student);

    @Query("select a from Application a where a.studentId=:student and (:status is null or a.status=:status)")
    Page<Application> byStudent(long student, Application.Status status, Pageable page);

    @Query("select a from Application a where a.jobId=:job and (:status is null or a.status=:status)")
    Page<Application> byJob(long job, Application.Status status, Pageable page);

    // The caller already holds the job write lock, so no application can be added during this scan.
    interface Candidate {
        long getId();
        long getRecipient();
    }

    @Query("""
            select a.id as id,p.userId as recipient from Application a join StudentProfile p on p.id=a.studentId
            where a.jobId=:job and a.status in :statuses order by a.id
            """)
    List<Candidate> candidates(long job,Collection<Application.Status> statuses);
}
