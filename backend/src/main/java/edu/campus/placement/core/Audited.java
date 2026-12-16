package edu.campus.placement.core;

import java.time.Instant;
import jakarta.persistence.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@MappedSuperclass
@EntityListeners(AuditingEntityListener.class)
abstract class Audited {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @CreatedDate @Column(updatable=false,columnDefinition="datetime(3)") Instant createdAt;
    @LastModifiedDate @Column(columnDefinition="datetime(3)") Instant updatedAt;
}
