package edu.campus.placement.core;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.Optional;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.jpa.repository.Query;
import edu.campus.placement.common.ApiFailure;

@Entity @Table(name="drives")
class Drive extends Audited {
    static final ZoneId ZONE=ZoneId.of("Asia/Kolkata");
    enum Status { DRAFT, ACTIVE, CLOSED }
    String name;
    @Column(columnDefinition="text") String description;
    LocalDate startDate,endDate;
    @Enumerated(EnumType.STRING) @Column(columnDefinition="varchar(20)") Status status=Status.DRAFT;
    Long createdBy;
    @Schema(name="DriveForm")
    record Form(@NotBlank @Size(max=150) String name,String description,@NotNull LocalDate startDate,@NotNull LocalDate endDate) {}
    @Schema(name="DriveView")
    record View(long id,String name,String description,LocalDate startDate,LocalDate endDate,Status status,boolean overdue,long createdBy) {}
    View view(Clock clock) {
        return new View(id,name,description,startDate,endDate,status,status==Status.ACTIVE && endDate.isBefore(LocalDate.now(clock.withZone(ZONE))),createdBy);
    }
    void apply(Form f) {
        if (f.endDate.isBefore(f.startDate)) throw ApiFailure.invalid("endDate","End date precedes start date");
        name=f.name.strip(); description=f.description; startDate=f.startDate; endDate=f.endDate;
    }
    static Instant endExclusive(LocalDate last) { return last.plusDays(1).atStartOfDay(ZONE).toInstant(); }
}
interface Drives extends JpaRepository<Drive,Long> {
    Page<Drive> findByStatus(Drive.Status status,Pageable pageable);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select d from Drive d where d.id=:id") Optional<Drive> lock(long id);
    @Lock(LockModeType.PESSIMISTIC_READ) @Query("select d from Drive d where d.id=:id") Optional<Drive> share(long id);
}
