package edu.campus.placement.core;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.jpa.repository.Query;

@Entity @Table(name="companies")
class Company extends Audited {
    Long recruiterUserId;
    String companyName, companyEmail, contactPhone, website, industry;
    @Column(columnDefinition="text") String description;
    enum Status { PENDING, APPROVED, REJECTED }
    @Enumerated(EnumType.STRING) @Column(columnDefinition="varchar(20)") Status approvalStatus=Status.PENDING;
    String rejectionReason;
    Long reviewedBy;
    @Column(columnDefinition="datetime(3)") Instant reviewedAt;

    @Schema(name="CompanyForm")
    record Form(@NotBlank @Size(max=150) String companyName,@NotBlank @Email @Size(max=150) String companyEmail,
                @NotBlank @Size(max=15) String contactPhone,@Size(max=255) String website,
                @NotBlank @Size(max=100) String industry,String description) {}
    @Schema(name="CompanyView")
    record View(long id,long recruiterUserId,String companyName,String companyEmail,String contactPhone,String website,
                String industry,String description,Status approvalStatus,String rejectionReason,Long reviewedBy,Instant reviewedAt) {}
    View view() {
        return new View(id,recruiterUserId,companyName,companyEmail,contactPhone,website,industry,description,
                approvalStatus,rejectionReason,reviewedBy,reviewedAt);
    }
    void edit(Form form) {
        String name=form.companyName.strip(), email=form.companyEmail.strip().toLowerCase(Locale.ROOT);
        boolean material=!Objects.equals(name,companyName) || !Objects.equals(email,companyEmail) || !Objects.equals(website,form.website);
        if (approvalStatus==Status.REJECTED || (approvalStatus==Status.APPROVED && material)) {
            approvalStatus=Status.PENDING; reviewedBy=null; reviewedAt=null; rejectionReason=null;
        }
        companyName=name; companyEmail=email; contactPhone=form.contactPhone; website=form.website;
        industry=form.industry; description=form.description;
    }
}
interface Companies extends JpaRepository<Company,Long> {
    Optional<Company> findByRecruiterUserId(long user);
    @Query("select c.id from Company c where c.recruiterUserId=:user") Optional<Long> findIdByOwner(long user);
    Page<Company> findByApprovalStatus(Company.Status status,Pageable pageable);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select c from Company c where c.id=:id")
    Optional<Company> lockCompany(long id);
}
