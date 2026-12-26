package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import edu.campus.placement.service.storage.StorageService;
import jakarta.servlet.http.Part;
import java.io.*;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@PreAuthorize("hasRole('STUDENT') and #user == principal")
class ResumeService {
    private final Profiles profiles;
    private final Resumes resumes;
    private final StorageService storage;
    private final ResumeCleanup cleanup;
    private final Clock clock;

    ResumeService(Profiles profiles, Resumes resumes, StorageService storage, ResumeCleanup cleanup, Clock clock) {
        this.profiles=profiles;
        this.resumes=resumes;
        this.storage=storage;
        this.cleanup=cleanup;
        this.clock=clock;
    }

    @Transactional(readOnly=true)
    public Pages<Resume.View> list(User user,int page,int size,String sort) {
        long student=profiles.findByUserId(user.id()).orElseThrow(ResumeService::missing).id;
        var request=Pages.request(page,size,sort,"id","uploadedAt","originalFileName","sizeBytes","isDefault");
        return Pages.of(resumes.findByStudentId(student,request).map(Resume::view));
    }

    @Transactional(rollbackFor=IOException.class)
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    public Resume.View upload(User user,Part file) throws IOException {
        long student=lock(user);
        var upload=ResumeUpload.validate(file);
        long count=resumes.countByStudentId(student);
        if (count>=5) throw new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY,"RESUME_LIMIT_REACHED","At most five resumes are allowed");
        String key=ResumeUpload.key(student);
        try (var stream=file.getInputStream()) {
            storage.store(key,stream,upload.size(),ResumeUpload.PDF);
            cleanup.onCompletion(key,true);
        }
        var time=clock.instant().truncatedTo(ChronoUnit.MILLIS);
        return resumes.saveAndFlush(new Resume(student,upload,key,count==0,time)).view();
    }

    @Transactional
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    public Resume.View promote(User user,long id) {
        long student=lock(user);
        var target=owned(id,student);
        if (!target.isDefault) {
            resumes.clearDefault(student);
            target.isDefault=true;
        }
        return target.view();
    }

    @Transactional
    @Retryable(includes=PessimisticLockingFailureException.class,maxRetries=1,delay=0)
    public void delete(User user,long id) {
        long student=lock(user);
        var target=owned(id,student);
        if (resumes.referencesTo(id)>0)
            throw new ApiFailure(HttpStatus.UNPROCESSABLE_ENTITY,"RESUME_IN_USE","An application uses this resume");
        resumes.delete(target);
        resumes.flush(); // Release the unique default marker before promoting its replacement.
        if (target.isDefault) resumes.findFirstByStudentIdOrderByUploadedAtDescIdDesc(student)
                .ifPresent(next -> next.isDefault=true);
        cleanup.onCompletion(target.storageKey,false);
    }

    record Download(InputStream content, long size, Long applicationId) {}

    @PreAuthorize("hasAnyRole('STUDENT','RECRUITER','ADMIN') and #user == principal")
    @Transactional(readOnly=true)
    public Download download(User user,long id) throws IOException {
        Long application=null;
        switch (user.role()) {
            case "STUDENT" -> {
                long student=profiles.findByUserId(user.id()).orElseThrow(ResumeService::missing).id;
                var own=owned(id,student);
                return new Download(storage.load(own.storageKey),own.sizeBytes,null);
            }
            case "RECRUITER" -> application=resumes.recruiterApplication(id,user.id()).orElseThrow(ResumeService::missing);
            case "ADMIN" -> { }
            default -> throw missing();
        }
        var resume=resumes.findById(id).orElseThrow(ResumeService::missing);
        return new Download(storage.load(resume.storageKey),resume.sizeBytes,application);
    }

    private long lock(User user) {
        return profiles.lockOwn(user.id()).orElseThrow(ResumeService::missing).id;
    }

    private Resume owned(long id,long student) {
        return resumes.findByIdAndStudentId(id,student).orElseThrow(ResumeService::missing);
    }

    private static ApiFailure missing() {
        return new ApiFailure(HttpStatus.NOT_FOUND,"NOT_FOUND","Record not found");
    }
}
