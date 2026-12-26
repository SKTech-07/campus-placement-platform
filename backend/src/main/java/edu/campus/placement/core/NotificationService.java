package edu.campus.placement.core;

import jakarta.persistence.*;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class NotificationService {
    enum Type {
        APPLICATION_SUBMITTED("APPLICATION","Application submitted"),
        APPLICATION_WITHDRAWN("APPLICATION","Application withdrawn"),
        APPLICATION_STATUS_CHANGED("APPLICATION","Application status changed"),
        JOB_CANCELLED("JOB","Job cancelled"),
        INTERVIEW_SCHEDULED("INTERVIEW","Interview scheduled"),
        INTERVIEW_RESCHEDULED("INTERVIEW","Interview rescheduled"),
        INTERVIEW_CANCELLED("INTERVIEW","Interview cancelled");

        final String relatedType,message;
        Type(String relatedType,String message) { this.relatedType=relatedType; this.message=message; }
    }

    private record Notice(Type type,long recipient,long relatedId,String message) {
        Notice(Type type,long recipient,long relatedId) { this(type,recipient,relatedId,type.message); }
    }
    private final DateTimeFormatter interviewTime;
    private final ApplicationEventPublisher events;
    private final EntityManager entities;
    private final TransactionTemplate delivery;

    NotificationService(ApplicationEventPublisher events,EntityManager entities,PlatformTransactionManager transactions,
                        @Value("${app.scheduling-zone}") String zone) {
        interviewTime=DateTimeFormatter.ofPattern("dd MMM uuuu HH:mm 'IST'",Locale.ENGLISH).withZone(ZoneId.of(zone));
        this.events=events;
        this.entities=entities;
        delivery=new TransactionTemplate(transactions);
        delivery.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void interview(Type type,long student,Interview interview) {
        String message=type.message+" — "+interviewTime.format(interview.scheduledAt);
        events.publishEvent(new Notice(type,student,interview.id,message));
    }

    void submitted(Application app,long student,long recruiter) {
        events.publishEvent(new Notice(Type.APPLICATION_SUBMITTED,student,app.id));
        events.publishEvent(new Notice(Type.APPLICATION_SUBMITTED,recruiter,app.id));
    }

    void withdrawn(Application app,long recruiter) {
        events.publishEvent(new Notice(Type.APPLICATION_WITHDRAWN,recruiter,app.id));
    }

    void statusChanged(Application app,long student) {
        events.publishEvent(new Notice(Type.APPLICATION_STATUS_CHANGED,student,app.id));
    }

    void cancelled(Job job,long student,Iterable<Long> cancelledInterviews) {
        events.publishEvent(new Notice(Type.JOB_CANCELLED,student,job.id));
        for (long id:cancelledInterviews) events.publishEvent(new Notice(Type.INTERVIEW_CANCELLED,student,id));
    }

    @TransactionalEventListener(phase=TransactionPhase.AFTER_COMMIT)
    void deliver(Notice event) {
        try {
            delivery.executeWithoutResult(tx->entities.persist(new Notification(event.type,event.recipient,event.relatedId,event.message)));
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(NotificationService.class).warn(
                    "Notification failed type={} recipientId={} relatedId={}",event.type,event.recipient,event.relatedId);
        }
    }
}

@Entity @Table(name="notifications")
@EntityListeners(AuditingEntityListener.class)
class Notification {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    long userId;
    String type,message,relatedType;
    Long relatedId;
    boolean isRead;
    @CreatedDate @Column(columnDefinition="datetime(3)") Instant createdAt;

    protected Notification() {}
    Notification(NotificationService.Type event,long recipient,long relatedId,String message) {
        userId=recipient;
        type=event.name();
        this.message=message;
        relatedType=event.relatedType;
        this.relatedId=relatedId;
    }
}
