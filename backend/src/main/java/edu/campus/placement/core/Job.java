package edu.campus.placement.core;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.swagger.v3.oas.annotations.media.Schema;
import edu.campus.placement.common.ApiFailure;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.jpa.repository.Query;

@Entity @Table(name="job_postings")
class Job extends Audited {
    enum Status { DRAFT, PUBLISHED, CLOSED, CANCELLED }
    enum Employment { FULL_TIME, INTERNSHIP, PART_TIME, CONTRACT }
    enum Period { YEARLY, MONTHLY }

    Long companyId, driveId;
    String title, jobRole, location;
    @Column(columnDefinition="text") String description;
    @Column(columnDefinition="text") String requiredSkills;
    @Enumerated(EnumType.STRING) @Column(columnDefinition="varchar(20)") Employment employmentType;
    @Enumerated(EnumType.STRING) @Column(columnDefinition="varchar(10)") Period salaryPeriod;
    @Enumerated(EnumType.STRING) @Column(columnDefinition="varchar(20)") Status status=Status.DRAFT;
    @Column(precision=12,scale=2) BigDecimal salaryMin,salaryMax;
    @Column(precision=4,scale=2) BigDecimal minCgpa;
    @Column(precision=5,scale=2) BigDecimal minTenthPercentage,minTwelfthPercentage;
    Short maxActiveBacklogs,graduationYear;
    @Column(columnDefinition="datetime(3)") Instant applicationDeadline,publishedAt;
    @org.hibernate.annotations.BatchSize(size=100)
    @ElementCollection @CollectionTable(name="job_eligible_departments",joinColumns=@JoinColumn(name="job_id"))
    @Column(name="department_id") Set<Long> eligibleDepartmentIds=new HashSet<>();

    @Schema(name="JobForm")
    record Form(@NotBlank @Size(max=150) String title,@NotBlank @Size(max=100) String jobRole,
                @NotBlank String description,String requiredSkills,@NotNull Employment employmentType,
                @NotBlank @Size(max=150) String location,Long driveId,
                @PositiveOrZero @Digits(integer=10,fraction=2) BigDecimal salaryMin,
                @PositiveOrZero @Digits(integer=10,fraction=2) BigDecimal salaryMax,Period salaryPeriod,
                @PositiveOrZero @DecimalMax("10") @Digits(integer=2,fraction=2) BigDecimal minCgpa,
                @PositiveOrZero @DecimalMax("100") @Digits(integer=3,fraction=2) BigDecimal minTenthPercentage,
                @PositiveOrZero @DecimalMax("100") @Digits(integer=3,fraction=2) BigDecimal minTwelfthPercentage,
                @PositiveOrZero Short maxActiveBacklogs,Short graduationYear,Set<@NotNull @Positive Long> eligibleDepartmentIds,
                @NotNull Instant applicationDeadline) {
        Set<Long> departments() { return eligibleDepartmentIds==null?Set.of():eligibleDepartmentIds; }
    }
    @Schema(name="JobView")
    record View(long id,long companyId,Status status,Instant publishedAt,
                @JsonUnwrapped Form fields) {}
    View view() {
        return new View(id,companyId,status,publishedAt,new Form(title,jobRole,description,requiredSkills,employmentType,
                location,driveId,salaryMin,salaryMax,salaryPeriod,minCgpa,minTenthPercentage,minTwelfthPercentage,
                maxActiveBacklogs,graduationYear,Set.copyOf(eligibleDepartmentIds),applicationDeadline));
    }
    private static boolean equalAmount(BigDecimal a,BigDecimal b) { return a==null?b==null:b!=null && a.compareTo(b)==0; }
    void edit(Form f,boolean hasApplications,Instant now) {
        if (status==Status.CLOSED || status==Status.CANCELLED) throw JobController.conflict("Final jobs cannot be edited");
        if ((f.salaryPeriod==null)!=(f.salaryMin==null && f.salaryMax==null))
            throw ApiFailure.invalid("salaryPeriod","Supply a period exactly when an amount is disclosed");
        if (f.salaryMin!=null && f.salaryMax!=null && f.salaryMin.compareTo(f.salaryMax)>0)
            throw ApiFailure.invalid("salaryMax","Maximum must be at least the minimum");
        if (status==Status.PUBLISHED) {
            if (!Objects.equals(driveId,f.driveId) || employmentType!=f.employmentType || !jobRole.equals(f.jobRole))
                throw JobController.conflict("Published job role, type and drive are fixed");
            if (!f.applicationDeadline.isAfter(now)) throw ApiFailure.invalid("applicationDeadline","Deadline must be in the future");
            if (hasApplications && (f.applicationDeadline.isBefore(applicationDeadline) || !equalAmount(minCgpa,f.minCgpa)
                    || !equalAmount(minTenthPercentage,f.minTenthPercentage) || !equalAmount(minTwelfthPercentage,f.minTwelfthPercentage)
                    || !Objects.equals(graduationYear,f.graduationYear) || !Objects.equals(maxActiveBacklogs,f.maxActiveBacklogs)
                    || !eligibleDepartmentIds.equals(f.departments())))
                throw JobController.conflict("Applications freeze eligibility and prevent shortening the deadline");
        }
        title=f.title; jobRole=f.jobRole; description=f.description; requiredSkills=f.requiredSkills;
        employmentType=f.employmentType; location=f.location; driveId=f.driveId; salaryMin=f.salaryMin;
        salaryMax=f.salaryMax; salaryPeriod=f.salaryPeriod; minCgpa=f.minCgpa; minTenthPercentage=f.minTenthPercentage;
        minTwelfthPercentage=f.minTwelfthPercentage; maxActiveBacklogs=f.maxActiveBacklogs; graduationYear=f.graduationYear;
        eligibleDepartmentIds.retainAll(f.departments()); eligibleDepartmentIds.addAll(f.departments());
        applicationDeadline=f.applicationDeadline;
    }
}
interface Jobs extends JpaRepository<Job,Long>,JpaSpecificationExecutor<Job> {
    @Lock(LockModeType.PESSIMISTIC_READ) @Query("select j from Job j where j.id=:id")
    Optional<Job> share(long id);
    Page<Job> findByCompanyId(long id,Pageable page);
    Page<Job> findByCompanyIdAndStatus(long id,Job.Status status,Pageable page);
    Optional<Job> findByIdAndCompanyId(long id,long companyId);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select j from Job j where j.id=:id and j.companyId=:company")
    Optional<Job> lock(long id,long company);
    @Query("select j.driveId from Job j where j.id=:id and j.companyId=:company") Optional<Long> drive(long id,long company);
}
