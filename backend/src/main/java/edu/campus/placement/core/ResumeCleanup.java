package edu.campus.placement.core;

import edu.campus.placement.service.storage.StorageService;
import java.io.IOException;
import java.time.*;
import org.slf4j.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.*;

@Component
public class ResumeCleanup {
    private static final Logger log=LoggerFactory.getLogger(ResumeCleanup.class);
    private final StorageService storage;
    private final Resumes resumes;
    private final Clock clock;

    ResumeCleanup(StorageService storage, Resumes resumes, Clock clock) {
        this.storage=storage;
        this.resumes=resumes;
        this.clock=clock;
    }

    void onCompletion(String key, boolean upload) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status==STATUS_UNKNOWN) {
                    // Losing the commit acknowledgement does not prove rollback. Never remove a linked file.
                    try {
                        if (resumes.committedId(key).isEmpty()) remove(key);
                    } catch (RuntimeException unavailable) {
                        log.warn("ORPHANED_RESUME_FILE key={} transaction=unknown",key);
                    }
                } else if (status==(upload ? STATUS_ROLLED_BACK : STATUS_COMMITTED)) {
                    remove(key);
                }
            }
        });
    }

    private void remove(String key) {
        try { storage.delete(key); }
        catch (IOException | RuntimeException failure) {
            log.warn("ORPHANED_RESUME_FILE key={}",key);
        }
    }

    @Scheduled(cron="0 0 3 * * SUN",zone="UTC")
    public void reconcile() {
        Instant cutoff=clock.instant().minus(Duration.ofHours(24));
        try {
            var old=storage.listKeys("resumes/").stream().filter(k -> k.lastModified().isBefore(cutoff))
                    .map(StorageService.StoredKey::key).toList();
            for (int from=0; from<old.size(); from+=500) {
                var batch=old.subList(from,Math.min(from+500,old.size()));
                var linked=resumes.referencedKeys(batch);
                for (String key : batch) if (!linked.contains(key)) remove(key);
            }
        } catch (IOException | RuntimeException failure) {
            log.warn("Resume reconciliation failed");
        }
    }
}
