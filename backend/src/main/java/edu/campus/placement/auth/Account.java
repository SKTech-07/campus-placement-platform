package edu.campus.placement.auth;

import jakarta.persistence.*;
import java.time.Instant;
import org.springframework.data.annotation.*;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(name="users")
@EntityListeners(AuditingEntityListener.class)
class Account {
    enum Role { STUDENT, RECRUITER, ADMIN }
    @jakarta.persistence.Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(nullable=false,length=120) String fullName;
    @Column(nullable=false,length=150) String email;
    @Column(nullable=false) String passwordHash;
    @Enumerated(EnumType.STRING) @Column(columnDefinition="varchar(20)") Role role;
    boolean active = true;
    boolean mustChangePassword;
    @CreatedDate @Column(updatable=false,columnDefinition="datetime(3)") Instant createdAt;
    @LastModifiedDate @Column(columnDefinition="datetime(3)") Instant updatedAt;
    protected Account() {}
    Account(String name, String email, String hash, Role role) {
        this.fullName=name; this.email=email; this.passwordHash=hash; this.role=role;
        mustChangePassword = role == Role.ADMIN;
    }
}
