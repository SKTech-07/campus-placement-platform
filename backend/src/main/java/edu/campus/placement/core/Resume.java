package edu.campus.placement.core;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Entity
@Table(name="resumes")
class Resume {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    long studentId;
    String originalFileName;
    String storageKey;
    String contentType;
    long sizeBytes;
    boolean isDefault;
    @Column(columnDefinition="datetime(3)") Instant uploadedAt;

    protected Resume() {}
    Resume(long studentId, ResumeUpload file, String key, boolean first, Instant time) {
        this.studentId=studentId;
        originalFileName=file.fileName();
        sizeBytes=file.size();
        storageKey=key;
        contentType=ResumeUpload.PDF;
        isDefault=first;
        uploadedAt=time;
    }

    record View(long id, String originalFileName, String contentType, long sizeBytes,
                boolean isDefault, Instant uploadedAt) {}

    View view() {
        return new View(id,originalFileName,contentType,sizeBytes,isDefault,uploadedAt);
    }
}

interface Resumes extends JpaRepository<Resume,Long> {
    Page<Resume> findByStudentId(long studentId, Pageable page);
    long countByStudentId(long studentId);
    Optional<Resume> findByIdAndStudentId(long id,long studentId);
    Optional<Resume> findByStudentIdAndIsDefaultTrue(long studentId);
    Optional<Resume> findFirstByStudentIdOrderByUploadedAtDescIdDesc(long studentId);

    @Modifying
    @Query("update Resume r set r.isDefault=false where r.studentId=:studentId and r.isDefault=true")
    void clearDefault(long studentId);

    @Query(value="SELECT COUNT(*) FROM applications WHERE resume_id=:id",nativeQuery=true)
    long referencesTo(long id);

    @Query(value="""
            SELECT MIN(a.id) FROM applications a
            JOIN job_postings j ON j.id=a.job_id JOIN companies c ON c.id=j.company_id
            WHERE a.resume_id=:id AND c.recruiter_user_id=:userId
            """,nativeQuery=true)
    Optional<Long> recruiterApplication(long id,long userId);

    @Query("select r.storageKey from Resume r where r.storageKey in :keys")
    Set<String> referencedKeys(Collection<String> keys);

    // After an ambiguous commit, wait for the original write to resolve on a separate connection.
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    @Query(value="SELECT id FROM resumes WHERE storage_key=:key FOR SHARE",nativeQuery=true)
    Optional<Long> committedId(String key);
}
