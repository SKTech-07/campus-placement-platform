package edu.campus.placement.core;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class ApplicationHistory {
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    ApplicationHistory(JdbcTemplate jdbc,NamedParameterJdbcTemplate named) {
        this.jdbc=jdbc;
        this.named=named;
    }

    void append(Application app,Application.Status from,Long actor,String note,Instant time) {
        jdbc.update("""
                INSERT INTO application_status_history(application_id,from_status,to_status,changed_by,note,changed_at)
                VALUES (?,?,?,?,?,?)
                """,app.id,from==null?null:from.name(),app.status.name(),actor,note,Timestamp.from(time));
    }

    // A locking read sees interviews committed while the application lock was being acquired.
    List<Long> scheduled(long id) {
        return jdbc.queryForList("""
                SELECT id FROM interviews WHERE application_id=? AND status='SCHEDULED' ORDER BY id FOR UPDATE
                """,Long.class,id);
    }

    Map<Long,List<Long>> cancelScheduled(List<Long> applications,Instant now) {
        var rounds=new HashMap<Long,List<Long>>();
        named.query("""
                SELECT id,application_id FROM interviews WHERE application_id IN (:ids)
                AND status='SCHEDULED' ORDER BY id FOR UPDATE
                """,Map.of("ids",applications),rs->{
            rounds.computeIfAbsent(rs.getLong("application_id"),ignored->new ArrayList<>()).add(rs.getLong("id"));
        });
        if (!rounds.isEmpty()) named.update("""
                UPDATE interviews SET status='CANCELLED',updated_at=:now
                WHERE application_id IN (:ids) AND status='SCHEDULED'
                """,Map.of("now",Timestamp.from(now),"ids",applications));
        return rounds;
    }

    record Entry(Application.Status fromStatus,Application.Status toStatus,String note,Instant changedAt) {}
    record Interview(long id,int roundNumber,String roundName,Instant scheduledAt,int durationMinutes,
                     String mode,String meetingLink,String venue,String status) {}

    List<Entry> entries(long id) {
        return jdbc.query("""
                SELECT from_status,to_status,note,changed_at FROM application_status_history
                WHERE application_id=? ORDER BY changed_at,id
                """,(rs,n)->new Entry(rs.getString(1)==null?null:Application.Status.valueOf(rs.getString(1)),
                Application.Status.valueOf(rs.getString(2)),rs.getString(3),rs.getTimestamp(4).toInstant()),id);
    }

    List<Interview> interviews(long id) {
        return jdbc.query("""
                SELECT id,round_number,round_name,scheduled_at,duration_minutes,mode,meeting_link,venue,status
                FROM interviews WHERE application_id=? ORDER BY round_number
                """,(rs,n)->new Interview(rs.getLong(1),rs.getInt(2),rs.getString(3),rs.getTimestamp(4).toInstant(),
                rs.getInt(5),rs.getString(6),rs.getString(7),rs.getString(8),rs.getString(9)),id);
    }
}
