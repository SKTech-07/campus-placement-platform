package edu.campus.placement;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.mysql.MySQLContainer;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseSchemaTest {
    static final MySQLContainer mysql = new MySQLContainer("mysql:8.4.13");
    Connection db;

    @BeforeAll
    static void migrate() throws SQLException {
        mysql.start();
        var config = Flyway.configure().dataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
        config.target("2").load().migrate();
        try (var connection = connect()) {
            var original = rows(connection, "SELECT CONCAT(id, ':', code, ':', name) FROM departments ORDER BY id");
            assertEquals(3, config.target("5").load().migrate().migrationsExecuted);
            try (var statement = connection.createStatement()) {
                statement.executeUpdate("""
                    INSERT INTO users (id, full_name, email, password_hash, role, created_at, updated_at)
                    VALUES (100, 'Existing user', 'existing@example.test', 'fixture', 'ADMIN', NOW(3), NOW(3))
                    """);
            }
            var flyway = config.target("latest").load();
            assertEquals(1, flyway.migrate().migrationsExecuted);
            assertEquals("6", flyway.info().current().getVersion().toString());
            assertEquals(List.of("ADMIN"), rows(connection, "SELECT role FROM users WHERE id=100"));
            flyway.validate();
            assertEquals(0, flyway.migrate().migrationsExecuted);
            assertEquals(original, rows(connection, "SELECT CONCAT(id, ':', code, ':', name) FROM departments ORDER BY id"));
        }
    }

    static Connection connect() throws SQLException {
        return DriverManager.getConnection(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
    }

    @AfterAll
    static void stop() { mysql.stop(); }

    @BeforeEach
    void populate() throws SQLException {
        db = connect();
        db.setAutoCommit(false);
        ScriptUtils.executeSqlScript(db, new ClassPathResource("schema-fixture.sql"));
    }

    @AfterEach
    void rollback() throws SQLException {
        try (var connection = db) { connection.rollback(); }
    }

    static List<String> rows(Connection connection, String sql) throws SQLException {
        var values = new ArrayList<String>();
        try (var statement = connection.createStatement(); var result = statement.executeQuery(sql)) {
            while (result.next()) values.add(result.getString(1));
        }
        return values;
    }

    void execute(String sql) throws SQLException {
        try (var statement = db.createStatement()) { statement.executeUpdate(sql); }
    }

    @ParameterizedTest
    @ValueSource(strings = {"STUDENT", "RECRUITER", "ADMIN"})
    void acceptsExactRole(String role) throws SQLException {
        updateRole(role);
        assertEquals(List.of(role), rows(db, "SELECT role FROM users WHERE id=1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"student", "Student", "recruiter", "ReCrUiTeR", "admin", "Admin", "ADMIN "})
    void rejectsNoncanonicalRole(String role) {
        var error = assertThrows(SQLException.class, () -> updateRole(role));
        assertEquals(3819, error.getErrorCode());
    }

    private void updateRole(String role) throws SQLException {
        try (var statement = db.prepareStatement("UPDATE users SET role=? WHERE id=1")) {
            statement.setString(1, role);
            assertEquals(1, statement.executeUpdate());
        }
    }

    @Test
    void tablesAndSeed() throws SQLException {
        assertEquals(List.of("application_status_history","applications","companies","departments","drives",
            "interviews","job_eligible_departments","job_postings","notifications","refresh_tokens","resumes",
            "student_profiles","users"), rows(db, """
                SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE()
                AND table_name <> 'flyway_schema_history' ORDER BY table_name
                """));
        assertEquals(List.of("AIDS:Artificial Intelligence and Data Science","CIVIL:Civil Engineering",
            "CSBS:Computer Science and Business Systems","CSE:Computer Science and Engineering",
            "ECE:Electronics and Communication Engineering","EEE:Electrical and Electronics Engineering",
            "IT:Information Technology","MCT:Mechatronics Engineering","MECH:Mechanical Engineering"),
            rows(db, "SELECT CONCAT(code,':',name) FROM departments WHERE active ORDER BY code"));
        assertEquals(List.of("9"), rows(db, "SELECT COUNT(*) FROM departments"));
    }

    @Test
    void relationshipsMatchSpecification() throws SQLException {
        var expected = List.of(
            "application_status_history.application_id=applications.id","application_status_history.changed_by=users.id",
            "applications.job_id=job_postings.id","applications.resume_id=resumes.id",
            "applications.student_id=resumes.student_id","applications.student_id=student_profiles.id",
            "companies.recruiter_user_id=users.id","companies.reviewed_by=users.id","drives.created_by=users.id",
            "interviews.application_id=applications.id","interviews.created_by=users.id",
            "job_eligible_departments.department_id=departments.id","job_eligible_departments.job_id=job_postings.id",
            "job_postings.company_id=companies.id","job_postings.drive_id=drives.id","notifications.user_id=users.id",
            "refresh_tokens.user_id=users.id","resumes.student_id=student_profiles.id",
            "student_profiles.department_id=departments.id","student_profiles.user_id=users.id","student_profiles.verified_by=users.id");
        var actual = rows(db, """
            SELECT CONCAT(table_name,'.',column_name,'=',referenced_table_name,'.',referenced_column_name)
            FROM information_schema.key_column_usage WHERE table_schema=DATABASE() AND referenced_table_name IS NOT NULL
            """);
        assertEquals(expected.stream().sorted().toList(), actual.stream().sorted().toList());
    }

    @Test
    void restrictsDeletesAndUpdatesOnAllForeignKeys() throws SQLException {
        assertEquals(List.of("20"), rows(db, """
            SELECT COUNT(*) FROM information_schema.referential_constraints
            WHERE constraint_schema=DATABASE() AND delete_rule='RESTRICT' AND update_rule='RESTRICT'
            """));
    }

    @Test
    void supportsDocumentedLookupIndexes() throws SQLException {
        var indexes = rows(db, """
            SELECT CONCAT(table_name, ':', GROUP_CONCAT(column_name ORDER BY seq_in_index))
            FROM information_schema.statistics WHERE table_schema=DATABASE()
            GROUP BY table_name,index_name
            """);
        for (String expected : List.of("job_postings:status,application_deadline","job_postings:company_id,status",
                "applications:job_id,status","applications:student_id,applied_at",
                "application_status_history:application_id,changed_at","interviews:scheduled_at",
                "notifications:user_id,is_read,created_at","companies:approval_status",
                "refresh_tokens:user_id,revoked_at","interviews:application_id,status","drives:status")) {
            assertTrue(indexes.contains(expected), expected);
        }
    }

    @Test
    void acceptsValidConditionalFields() throws SQLException {
        execute("UPDATE interviews SET mode='OFFLINE', meeting_link=NULL, venue='Room A'");
        execute("UPDATE companies SET approval_status='REJECTED', reviewed_by=3, reviewed_at=NOW(), rejection_reason='Incomplete'");
        execute("UPDATE companies SET approval_status='APPROVED', rejection_reason=NULL");
        execute("UPDATE student_profiles SET academic_verified=TRUE, verified_at=NOW(), verified_by=3");
        execute("UPDATE job_postings SET salary_max=1000, salary_period='MONTHLY'");
        execute("UPDATE refresh_tokens SET revoked_at=NOW(), revoked_reason='LOGOUT'");
        execute("UPDATE notifications SET related_type=NULL, related_id=NULL");
    }

    @ParameterizedTest
    @ValueSource(strings={
        "UPDATE job_postings SET salary_min=100", "UPDATE job_postings SET salary_max=100",
        "UPDATE job_postings SET salary_period='YEARLY'", "UPDATE job_postings SET salary_min=2,salary_max=1,salary_period='YEARLY'",
        "UPDATE job_postings SET salary_min=-1,salary_period='MONTHLY'", "UPDATE job_postings SET salary_max=-1,salary_period='MONTHLY'",
        "UPDATE interviews SET meeting_link=NULL", "UPDATE interviews SET meeting_link=' '", "UPDATE interviews SET venue='Room'",
        "UPDATE interviews SET mode='OFFLINE',meeting_link=NULL","UPDATE interviews SET mode='OFFLINE',venue='Room'",
        "UPDATE interviews SET mode='OFFLINE',meeting_link=NULL,venue=' '","UPDATE interviews SET duration_minutes=14",
        "UPDATE companies SET approval_status='APPROVED'", "UPDATE companies SET reviewed_by=3",
        "UPDATE companies SET approval_status='REJECTED', reviewed_by=3, reviewed_at=NOW()",
        "UPDATE student_profiles SET academic_verified=TRUE, verified_by=3", "UPDATE student_profiles SET verified_at=NOW()",
        "UPDATE student_profiles SET academic_verified=TRUE, verified_at=NOW()", "UPDATE student_profiles SET cgpa=11",
        "UPDATE resumes SET size_bytes=5242881 WHERE id=51", "UPDATE resumes SET size_bytes=0 WHERE id=51",
        "UPDATE applications SET status='OFFERED'", "UPDATE refresh_tokens SET revoked_reason='LOGOUT'",
        "UPDATE notifications SET related_id=NULL", "UPDATE notifications SET related_type=NULL",
        "UPDATE application_status_history SET to_status='SELECTED'", "UPDATE drives SET end_date=start_date - INTERVAL 1 DAY"
    })
    void rejectsCheckViolation(String sql) {
        assertEquals(3819, assertThrows(SQLException.class, () -> execute(sql)).getErrorCode());
    }

    @ParameterizedTest
    @ValueSource(strings={"UPDATE resumes SET is_default=TRUE WHERE id=51",
        "INSERT INTO applications (student_id,job_id,resume_id,applied_at,updated_at) VALUES (10,40,51,NOW(),NOW())",
        "UPDATE resumes SET storage_key='one' WHERE id=51",
        "INSERT INTO interviews (application_id,round_number,round_name,scheduled_at,mode,venue,created_by,created_at,updated_at) VALUES (60,1,'Repeat',NOW(),'OFFLINE','Room A',2,NOW(),NOW())",
        "UPDATE departments SET code='IT' WHERE code='CSE'"})
    void rejectsDuplicate(String sql) {
        assertEquals(1062, assertThrows(SQLException.class, () -> execute(sql)).getErrorCode());
    }

    @ParameterizedTest
    @ValueSource(strings={"UPDATE applications SET resume_id=52", "UPDATE interviews SET created_by=999",
        "UPDATE drives SET created_by=999", "UPDATE companies SET reviewed_by=999, reviewed_at=NOW(),approval_status='APPROVED'",
        "UPDATE student_profiles SET verified_by=999,verified_at=NOW(),academic_verified=TRUE"})
    void rejectsMissingParent(String sql) {
        assertEquals(1452, assertThrows(SQLException.class, () -> execute(sql)).getErrorCode());
    }

    @Test
    void protectsReferencedResume() {
        assertEquals(1451, assertThrows(SQLException.class, () -> execute("DELETE FROM resumes WHERE id=50")).getErrorCode());
    }
}
