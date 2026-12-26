package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import edu.campus.placement.service.storage.*;
import jakarta.servlet.http.Part;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockPart;
import org.springframework.transaction.support.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("m7")
class ResumeTest {
    final byte[] pdf="%PDF-1.7".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    final Clock clock=Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"),ZoneOffset.UTC);
    final Profiles profiles=mock(Profiles.class);
    final Resumes rows=mock(Resumes.class);
    final StorageService storage=mock(StorageService.class);
    final ResumeCleanup cleanup=new ResumeCleanup(storage,rows,clock);
    final ResumeService service=new ResumeService(profiles,rows,storage,cleanup,clock);
    final User actor=new User(12L,"Student","example@example.test","STUDENT",false);

    @BeforeEach void prepare() {
        StudentProfile student=new StudentProfile();
        student.id=42L;
        when(profiles.lockOwn(12L)).thenReturn(Optional.of(student));
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach void clear() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    MockPart part(String name,String type,byte[] bytes) {
        var file=new MockPart("file",name,bytes);
        file.getHeaders().set("Content-Type",type);
        return file;
    }

    @Test void rejectsBadSignatureExtensionAndContentType() throws Exception {
        for (var invalid : List.of(part("cv.pdf","application/pdf",new byte[4]),
                part("cv.pdf","application/pdf","%PDF!".getBytes()),
                part("cv.pdf.exe","application/pdf",pdf),part("cv.pdf","text/plain",pdf))) {
            assertEquals("UNSUPPORTED_FILE_TYPE",assertThrows(ApiFailure.class,()->ResumeUpload.validate(invalid)).code);
        }
        assertEquals(pdf.length,ResumeUpload.validate(part("cv.PDF","application/pdf",pdf)).size());
    }

    @Test void checksDeclaredLengthBeforeReading() throws Exception {
        Part file=mock(Part.class);
        when(file.getHeader("Content-Length")).thenReturn("5242881");
        assertEquals("FILE_TOO_LARGE",assertThrows(ApiFailure.class,()->ResumeUpload.validate(file)).code);
        verify(file,never()).getInputStream();
    }

    @Test void stopsAtOneByteBeyondLimitEvenWhenBothSizesLie() throws Exception {
        Part file=mock(Part.class);
        when(file.getHeader("Content-Length")).thenReturn("5");
        when(file.getSize()).thenReturn(5L);
        var input=new ByteArrayInputStream(Arrays.copyOf(pdf,ResumeUpload.LIMIT+10));
        when(file.getInputStream()).thenReturn(input);
        assertEquals("FILE_TOO_LARGE",assertThrows(ApiFailure.class,()->ResumeUpload.validate(file)).code);
        assertEquals(9,input.available());
    }

    @Test void generatedKeysAreUniqueAndStorageRejectsEscapes(@TempDir Path temp) throws Exception {
        Path root=temp.resolve("private");
        var local=new LocalStorageService(root.toString());
        String key=ResumeUpload.key(42);
        assertNotEquals(key,ResumeUpload.key(42));
        assertTrue(key.startsWith("resumes/42/"));
        for (String bad : List.of("../cv.pdf","/tmp/cv.pdf","resumes/42/../../cv.pdf","resumes\\42\\cv.pdf"))
            assertThrows(IllegalArgumentException.class,()->local.load(bad));
        Files.createSymbolicLink(root.resolve("resumes"),temp);
        assertThrows(IOException.class,()->local.store(key,new ByteArrayInputStream(pdf),pdf.length,ResumeUpload.PDF));
        assertTrue(local.listKeys("resumes/").isEmpty());
    }

    @Test void incompleteWritesAreRemovedAndExistingKeysCannotBeOverwritten(@TempDir Path temp) throws Exception {
        var local=new LocalStorageService(temp.toString());
        String key=ResumeUpload.key(42);
        assertThrows(IOException.class,()->local.store(key,new ByteArrayInputStream(pdf),pdf.length+1,ResumeUpload.PDF));
        assertFalse(local.exists(key));
        local.store(key,new ByteArrayInputStream(pdf),pdf.length,ResumeUpload.PDF);
        assertThrows(FileAlreadyExistsException.class,()->local.store(key,new ByteArrayInputStream(pdf),pdf.length,ResumeUpload.PDF));
        try (var input=local.load(key)) { assertArrayEquals(pdf,input.readAllBytes()); }
    }

    Resume resume(long id,boolean first) {
        var r=new Resume(42,new ResumeUpload("cv.pdf",pdf.length),ResumeUpload.key(42),first,clock.instant());
        r.id=id;
        when(rows.findByIdAndStudentId(id,42)).thenReturn(Optional.of(r));
        return r;
    }

    @Test void sixthUploadStopsBeforeStorage() {
        when(rows.countByStudentId(42)).thenReturn(5L);
        var file=part("cv.pdf",ResumeUpload.PDF,pdf);
        assertEquals("RESUME_LIMIT_REACHED",assertThrows(ApiFailure.class,()->service.upload(actor,file)).code);
        verifyNoInteractions(storage);
    }

    @Test void promotionClearsPreviousMarkerAndIsIdempotent() {
        var target=resume(10,false);
        assertTrue(service.promote(actor,10).isDefault());
        assertTrue(target.isDefault);
        service.promote(actor,10);
        verify(rows,times(1)).clearDefault(42);
    }

    @Test void inUseResumeCannotBeDeleted() {
        resume(10,true);
        when(rows.referencesTo(10)).thenReturn(1L);
        assertEquals("RESUME_IN_USE",assertThrows(ApiFailure.class,()->service.delete(actor,10)).code);
        verify(rows,never()).delete(any(Resume.class));
        verifyNoInteractions(storage);
    }

    @Test void deletionFlushesBeforePromotionAndCleansOnlyAfterCommit() throws Exception {
        var first=resume(10,true);
        var next=resume(11,false);
        when(rows.findFirstByStudentIdOrderByUploadedAtDescIdDesc(42)).thenReturn(Optional.of(next));
        service.delete(actor,10);
        var sequence=inOrder(rows);
        sequence.verify(rows).delete(first);
        sequence.verify(rows).flush();
        sequence.verify(rows).findFirstByStudentIdOrderByUploadedAtDescIdDesc(42);
        assertTrue(next.isDefault);
        verifyNoInteractions(storage);
        doThrow(new IOException("private details")).when(storage).delete(first.storageKey);
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(ResumeCleanup.class);
        var events=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            complete(TransactionSynchronization.STATUS_COMMITTED);
            verify(storage).delete(first.storageKey);
            var event=events.list.getFirst();
            assertEquals(ch.qos.logback.classic.Level.WARN,event.getLevel());
            assertEquals("ORPHANED_RESUME_FILE key="+first.storageKey,event.getFormattedMessage());
            assertNull(event.getThrowableProxy());
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }

    void complete(int status) {
        TransactionSynchronizationManager.getSynchronizations().forEach(callback->callback.afterCompletion(status));
    }

    @Test void rollbackRemovesNewFileButPreservesExistingFile() throws Exception {
        String added=ResumeUpload.key(42),existing=ResumeUpload.key(42);
        cleanup.onCompletion(added,true);
        cleanup.onCompletion(existing,false);
        complete(TransactionSynchronization.STATUS_ROLLED_BACK);
        verify(storage).delete(added);
        verify(storage,never()).delete(existing);
    }

    @Test void uncertainCommitOnlyRemovesConfirmedOrphans() throws Exception {
        String linked=ResumeUpload.key(42),orphan=ResumeUpload.key(42),unknown=ResumeUpload.key(42);
        when(rows.committedId(linked)).thenReturn(Optional.of(10L));
        when(rows.committedId(orphan)).thenReturn(Optional.empty());
        when(rows.committedId(unknown)).thenThrow(new IllegalStateException());
        for (String key : List.of(linked,orphan,unknown)) cleanup.onCompletion(key,true);
        complete(TransactionSynchronization.STATUS_UNKNOWN);
        verify(storage).delete(orphan);
        verifyNoMoreInteractions(storage);
    }

    @Test void reconciliationUsesStrictAgeCutoffAndChecksReferencesInBulk() throws Exception {
        Instant cutoff=clock.instant().minus(Duration.ofDays(1));
        when(storage.listKeys("resumes/")).thenReturn(List.of(new StorageService.StoredKey("old",cutoff.minusSeconds(1)),
                new StorageService.StoredKey("linked",cutoff.minusSeconds(1)),new StorageService.StoredKey("edge",cutoff)));
        when(rows.referencedKeys(List.of("old","linked"))).thenReturn(Set.of("linked"));
        cleanup.reconcile();
        verify(storage).delete("old");
        verify(storage,never()).delete("linked");
        verify(storage,never()).delete("edge");
    }
}
