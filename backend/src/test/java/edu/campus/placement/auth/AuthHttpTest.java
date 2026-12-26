package edu.campus.placement.auth;

import static org.junit.jupiter.api.Assertions.*;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import java.net.*;
import java.net.http.*;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.Year;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.sql.SQLException;
import jakarta.persistence.EntityManager;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.*;
import org.springframework.aop.framework.Advised;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import edu.campus.placement.TestDatabase;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "JWT_SECRET="+AccessTokensTest.VECTOR,"ADMIN_EMAIL=bootstrap@example.test","ADMIN_PASSWORD=TestOnly9Initial",
    "LOGIN_IP_PER_MINUTE=1000","APP_ALLOWED_ORIGINS=http://localhost:5173"})
class AuthHttpTest {
    @org.junit.jupiter.api.io.TempDir static java.nio.file.Path resumeRoot;
    static TestDatabase database;
    @DynamicPropertySource static void database(DynamicPropertyRegistry props) {
        props.add("storage.type",()->"local");
        props.add("storage.local.path",()->resumeRoot.toString());
        database=new TestDatabase("http");
        props.add("spring.datasource.url",()->database.url);
        props.add("spring.datasource.username",()->database.username);
        props.add("spring.datasource.password",()->database.password);
    }
    @AfterAll static void stop() { if (database!=null) database.close(); }
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client=HttpClient.newHttpClient();
    HttpRequest request(String method,String path,Map<String,?> body,String... headers) throws Exception {
        var r=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path));
        if(headers.length!=0) r.headers(headers);
        return r.header("Content-Type","application/json").method(method,body==null?HttpRequest.BodyPublishers.noBody():
            HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
    }
    HttpResponse<String> send(HttpRequest r) throws Exception { return client.send(r,HttpResponse.BodyHandlers.ofString()); }
    HttpResponse<String> post(String path,Map<String,?> body,String... headers) throws Exception {
        return send(request("POST","/api/auth/"+path,body,headers));
    }
    String field(HttpResponse<String> r,String name) { return json.readTree(r.body()).get(name).asString(); }
    String cookie(HttpResponse<String> r) { return r.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0]; }
    static final String PW="TestOnly9Academic";
    Map<String,String> registration(String email) {
        return Map.of("email",email,"fullName","Test User","password",PW,"registrationNumber",UUID.randomUUID().toString());
    }
    @Autowired AuthService auth;
    @Autowired edu.campus.placement.core.JobExpiry expiry;
    String actor(Account.Role role) throws Exception {
        String email=UUID.randomUUID()+"@example.test";
        auth.register("Integration actor",email,PW,UUID.randomUUID().toString(),role);
        if (role==Account.Role.ADMIN) {
            // Dedicated test actor. The actual first-admin password flow has its own HTTP test.
            jdbc.update("UPDATE users SET must_change_password=false WHERE email=?",email);
        }
        return "Bearer "+field(post("login",Map.of("email",email,"password",PW)),"accessToken");
    }
    HttpResponse<String> api(String method,String path,Map<String,?> body,String bearer) throws Exception {
        return send(request(method,"/api/"+path,body,"Authorization",bearer));
    }

    JsonNode error(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode());
        var body = json.readTree(response.body());
        var keys = new HashSet<>(List.of("status","code","timestamp","path","error","requestId","message"));
        if (status == 400) keys.add("fieldErrors");
        assertEquals(keys, body.propertyNames());
        assertEquals(status, body.get("status").asInt());
        assertEquals(code, body.get("code").asString());
        assertEquals(response.request().uri().getPath(), body.get("path").asString());
        assertEquals(response.headers().firstValue("X-Request-Id").orElseThrow(),body.get("requestId").asString());
        Instant.parse(body.get("timestamp").asString());
        assertFalse(body.get("error").asString().isBlank());
        assertFalse(body.get("message").asString().isBlank());
        if (status == 400) {
            var fields = body.get("fieldErrors");
            assertTrue(fields.isArray() && fields.size() > 0);
            for (var issue : fields) {
                assertEquals(Set.of("field","message"), issue.propertyNames());
                assertFalse(issue.get("field").asString().isBlank());
                assertFalse(issue.get("message").asString().isBlank());
            }
        }
        return body;
    }

    @Test void registrationAndLoginStoreUtcAcrossJpaAndJdbc() throws Exception {
        Instant start = Instant.now().minusMillis(1);
        String student = actor(Account.Role.STUDENT);
        Instant end = Instant.now().plusMillis(1);
        long id = json.readTree(api("GET","auth/me",null,student).body()).get("id").asLong();
        var audit = jdbc.queryForMap("""
                SELECT u.created_at AS accountCreated, u.updated_at AS accountUpdated,
                       p.created_at AS profileCreated, p.updated_at AS profileUpdated,
                       t.created_at AS tokenCreated, t.expires_at AS tokenExpires
                FROM users u JOIN student_profiles p ON p.user_id=u.id
                             JOIN refresh_tokens t ON t.user_id=u.id
                WHERE u.id=?
                """,id);
        // Read DATETIME as wall-clock fields so a reverse driver conversion cannot hide a shift.
        Instant sample = Instant.parse("2026-01-01T23:45:00.123Z");
        var bound = jdbc.queryForObject("SELECT CAST(? AS DATETIME(3))", LocalDateTime.class,
                java.sql.Timestamp.from(sample));
        assertEquals(LocalDateTime.ofInstant(sample,ZoneOffset.UTC),bound);
        // Catch a missing session override even when the test runner itself uses UTC.
        String sessionZone = jdbc.queryForObject("SELECT @@session.time_zone",String.class);
        assertTrue(Set.of("+00:00","UTC").contains(sessionZone), "Expected explicit UTC session, got "+sessionZone);
        for (var column : List.of("accountCreated","accountUpdated","profileCreated","profileUpdated","tokenCreated")) {
            Instant value = ((LocalDateTime) audit.get(column)).toInstant(ZoneOffset.UTC);
            assertFalse(value.isBefore(start) || value.isAfter(end), column+" outside UTC write window: "+value);
        }
        assertEquals(((LocalDateTime) audit.get("tokenCreated")).plusDays(7),audit.get("tokenExpires"));
    }

    @Nested @Tag("m9Http")
    class InterviewHttpTest {
        @Autowired ApplicationContext context;
        final ApplicationHttpTest fixture=new ApplicationHttpTest();
        final Instant start=java.time.LocalDate.now(ZoneOffset.UTC).plusDays(3).atTime(5,0).toInstant(ZoneOffset.UTC);
        final String interviews="recruiters/interviews";
        long app;

        @BeforeEach void prepare() throws Exception {
            fixture.prepare();
            app=fixture.submit();
            assertEquals(200,fixture.change(app,"SHORTLISTED").statusCode());
        }

        String schedule(long application) { return "recruiters/applications/"+application+"/interviews"; }

        Map<String,Object> form(Instant at) {
            var body=new HashMap<String,Object>();
            body.put("roundName","Technical");
            body.put("scheduledAt",at.toString());
            body.put("mode","OFFLINE");
            body.put("venue","Room 1");
            return body;
        }

        long book(Instant at) throws Exception {
            var response=api("POST",schedule(app),form(at),fixture.recruiter);
            assertEquals(201,response.statusCode());
            assertEquals(at.toString(),field(response,"scheduledAt"));
            return fixture.id(response);
        }

        HttpResponse<String> status(long id,String value) throws Exception {
            return api("PATCH",interviews+"/"+id+"/status",Map.of("status",value),fixture.recruiter);
        }

        @Test void interviewApiDocumentsSecurityAndConflicts() throws Exception {
            var paths=json.readTree(send(request("GET","/v3/api-docs",null)).body()).get("paths");
            for (var route:Map.of("recruiters/applications/{id}/interviews","post",interviews,"get",
                    interviews+"/{id}","put",interviews+"/{id}/status","patch","students/interviews","get").entrySet()) {
                var op=paths.get("/api/"+route.getKey()).get(route.getValue());
                assertTrue(op.at("/security/0").has("bearerAuth"));
                assertTrue(op.get("responses").has("403"));
                if (!route.getValue().equals("get")) {
                    var conflict=op.at("/responses/409/description").asString();
                    assertTrue(conflict.contains("CONCURRENT_MODIFICATION"));
                    assertEquals(!route.getKey().endsWith("/status"),conflict.contains("INTERVIEW_CLASH"));
                }
            }
        }

        @Test void retryExhaustionRollsBackInterviewHistoryAndNotices() throws Exception {
            var repo=context.getBean("interviews",Advised.class);
            var tries=new AtomicInteger();
            MethodInterceptor fail=call->{
                var value=call.proceed();
                if (call.getMethod().getName().equals("saveAndFlush")) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void beforeCommit(boolean readOnly) {
                            tries.incrementAndGet();
                            throw new org.springframework.dao.CannotAcquireLockException("test lock failure");
                        }
                    });
                }
                return value;
            };
            repo.addAdvice(0,fail);
            try {
                error(api("POST",schedule(app),form(start),fixture.recruiter),409,"CONCURRENT_MODIFICATION");
                assertEquals(2,tries.get());
                assertEquals(0,fixture.count("interviews WHERE application_id=?",app));
                assertEquals(1,fixture.count("applications WHERE id=? AND status='SHORTLISTED'",app));
                assertEquals(0,fixture.count("application_status_history WHERE application_id=? AND to_status='INTERVIEW_SCHEDULED'",app));
                assertEquals(0,fixture.count("notifications WHERE user_id=? AND related_type='INTERVIEW'",fixture.studentUser));
            } finally { repo.removeAdvice(fail); }
        }

        @Test void firstRoundTransitionsOnceAndUsesUtcAndAuditedRecruiter() throws Exception {
            long first=book(start),second=book(start.plusSeconds(3600));
            assertEquals(1,fixture.count("""
                    interviews WHERE id=? AND application_id=? AND round_number=1 AND created_by=?
                    AND duration_minutes=60 AND status='SCHEDULED' AND created_at<=updated_at
                    """,first,app,fixture.recruiterUser));
            assertEquals(start,jdbc.queryForObject("SELECT scheduled_at FROM interviews WHERE id=?",
                    LocalDateTime.class,first).toInstant(ZoneOffset.UTC));
            assertEquals(1,fixture.count("interviews WHERE id=? AND round_number=2",second));
            assertEquals(1,fixture.count("""
                    application_status_history WHERE application_id=? AND from_status='SHORTLISTED'
                    AND to_status='INTERVIEW_SCHEDULED' AND changed_by IS NULL
                    """,app));
            assertNotice(first,"INTERVIEW_SCHEDULED","10:30 IST");
        }

        void assertNotice(long id,String type,String time) {
            assertEquals(1,fixture.notices(fixture.studentUser,type,"INTERVIEW",id));
            assertEquals(1,fixture.count("notifications WHERE type=? AND related_id=? AND message LIKE ?",
                    type,id,"%"+time+"%"));
        }

        @Test void rejectsUnshortlistedAndForeignRecruiterAndWrongRole() throws Exception {
            long other=fixture.id(api("POST","students/jobs/"+fixture.anotherJob()+"/applications",null,fixture.student));
            error(api("POST",schedule(other),form(start),fixture.recruiter),409,"INVALID_STATUS_TRANSITION");
            String stranger=actor(Account.Role.RECRUITER);
            error(api("POST",schedule(app),form(start),stranger),404,"NOT_FOUND");
            assertEquals(403,api("POST",schedule(app),form(start),fixture.student).statusCode());
            long id=book(start);
            error(api("PUT",interviews+"/"+id,form(start),stranger),404,"NOT_FOUND");
            error(api("PATCH",interviews+"/"+id+"/status",Map.of("status","CANCELLED"),stranger),404,"NOT_FOUND");
            assertEquals(1,fixture.count("interviews WHERE id=? AND status='SCHEDULED'",id));
        }

        @Test void scopedListsSoonestFirstWithPagination() throws Exception {
            book(start.plusSeconds(7200));
            long earliest=book(start);
            for (String role:List.of("students","recruiters")) {
                String path=role+"/interviews?size=1";
                boolean student=role.equals("students");
                String own=student?fixture.student:fixture.recruiter;
                var page=json.readTree(api("GET",path,null,own).body());
                assertEquals(2,page.get("totalElements").asInt());
                assertEquals(1,page.get("content").size());
                assertEquals(earliest,page.get("content").get(0).get("id").asLong());
                String stranger=actor(student?Account.Role.STUDENT:Account.Role.RECRUITER);
                assertEquals("0",field(api("GET",path,null,stranger),"totalElements"));
            }
        }

        @Test void rejectsInvalidTimesModesDurationAndClientRounds() throws Exception {
            var missing=form(start);
            missing.remove("venue");
            var online=new HashMap<>(missing);
            online.put("mode","ONLINE");
            for (var invalid:List.of(missing,online,form(Instant.EPOCH)))
                error(api("POST",schedule(app),invalid,fixture.recruiter),400,"VALIDATION_FAILED");
            for (var extra:List.of(Map.of("durationMinutes",14),Map.of("durationMinutes",481),
                    Map.of("durationMinutes",15.5),Map.of("roundNumber",1),Map.of("meetingLink","https://example.org"),
                    Map.of("scheduledAt","2027-01-01T10:30:00"))) {
                var invalid=form(start);
                invalid.putAll(extra);
                error(api("POST",schedule(app),invalid,fixture.recruiter),400,"VALIDATION_FAILED");
            }
            assertEquals(0,fixture.count("interviews WHERE application_id=?",app));
            online.put("meetingLink","https://example.org");
            online.put("durationMinutes",15);
            long id=fixture.id(api("POST",schedule(app),online,fixture.recruiter));
            online.put("durationMinutes",481);
            error(api("PUT",interviews+"/"+id,online,fixture.recruiter),400,"VALIDATION_FAILED");
            online.put("durationMinutes",480);
            assertEquals(200,api("PUT",interviews+"/"+id,online,fixture.recruiter).statusCode());
            assertEquals(0,fixture.notices(fixture.studentUser,"INTERVIEW_RESCHEDULED","INTERVIEW",id));
        }

        @Test void editExcludesSelfButChecksOtherRoundsAndCancellationKeepsApplication() throws Exception {
            long first=book(start);
            book(start.plusSeconds(7200));
            String path=interviews+"/"+first;
            error(api("PUT",path,form(start.plusSeconds(3601)),fixture.recruiter),409,"INTERVIEW_CLASH");
            error(api("PUT",path,form(Instant.EPOCH),fixture.recruiter),400,"VALIDATION_FAILED");
            var moved=api("PUT",path,form(start.plusSeconds(900)),fixture.recruiter);
            assertEquals("1",field(moved,"roundNumber"));
            assertNotice(first,"INTERVIEW_RESCHEDULED","10:45 IST");
            assertEquals(200,status(first,"CANCELLED").statusCode());
            assertNotice(first,"INTERVIEW_CANCELLED","10:45 IST");
            assertEquals(1,fixture.count("applications WHERE id=? AND status='INTERVIEW_SCHEDULED'",app));
            assertEquals(1,fixture.count("interviews WHERE id=? AND round_number=3",book(start)));
        }

        @Test void finalStatesCannotBeEditedOrReopenedAndDoNotClash() throws Exception {
            for (String value:List.of("NO_SHOW","COMPLETED","CANCELLED")) {
                long id=book(start);
                error(status(id,"SCHEDULED"),409,"INVALID_STATUS_TRANSITION");
                assertEquals(value,field(status(id,value),"status"));
                error(status(id,"COMPLETED"),409,"INVALID_STATUS_TRANSITION");
                error(api("PUT",interviews+"/"+id,form(start),fixture.recruiter),409,"INVALID_STATUS_TRANSITION");
            }
        }

        List<HttpResponse<String>> simultaneous(HttpRequest a,HttpRequest b) throws Exception {
            var ready=new CountDownLatch(2);
            var go=new CountDownLatch(1);
            try (var pool=Executors.newFixedThreadPool(2)) {
                var results=new ArrayList<Future<HttpResponse<String>>>();
                for (var req:List.of(a,b)) results.add(pool.submit(()->{
                    ready.countDown();
                    assertTrue(go.await(10,TimeUnit.SECONDS));
                    return send(req);
                }));
                assertTrue(ready.await(10,TimeUnit.SECONDS));
                go.countDown();
                return List.of(results.get(0).get(30,TimeUnit.SECONDS),results.get(1).get(30,TimeUnit.SECONDS));
            }
        }

        HttpRequest booking(long application,Instant at,String recruiter) throws Exception {
            return request("POST","/api/"+schedule(application),form(at),"Authorization",recruiter);
        }

        @Test void t05OverlapsAcrossRecruitersSerializeOnStudent() throws Exception {
            var other=new ApplicationHttpTest();
            other.prepare();
            long second=other.id(api("POST",other.apply,null,fixture.student));
            assertEquals(200,other.change(second,"SHORTLISTED").statusCode());
            for (int i=0;i<50;i++) {
                Instant at=start.plusSeconds(i*7200L);
                var results=simultaneous(booking(app,at,fixture.recruiter),booking(second,at.plusSeconds(3599),other.recruiter));
                assertEquals(1,results.stream().filter(r->r.statusCode()==201).count());
                error(results.stream().filter(r->r.statusCode()!=201).findFirst().orElseThrow(),409,"INTERVIEW_CLASH");
            }
            assertEquals(50,fixture.count("interviews WHERE application_id IN (?,?)",app,second));
        }

        @Test void t06BackToBackRacesHaveGaplessRounds() throws Exception {
            for (int i=0;i<50;i++) {
                Instant at=start.plusSeconds(i*7200L);
                var results=simultaneous(booking(app,at,fixture.recruiter),booking(app,at.plusSeconds(3600),fixture.recruiter));
                for (var result:results) assertEquals(201,result.statusCode());
            }
            assertEquals(java.util.stream.IntStream.rangeClosed(1,100).boxed().toList(),
                    jdbc.queryForList("SELECT round_number FROM interviews WHERE application_id=? ORDER BY round_number",Integer.class,app));
            assertEquals(1,fixture.count("application_status_history WHERE application_id=? AND to_status='INTERVIEW_SCHEDULED'",app));
        }
    }

    @Nested @Tag("m8Http")
    class ApplicationHttpTest {
        static final String MINE="students/applications";
        static final String REVIEW="recruiters/applications/";
        @Autowired ApplicationContext context;
        String student,recruiter,apply,applicants;
        long studentUser,recruiterUser,profile,resume,job;

        @BeforeEach void prepare() throws Exception {
            student=actor(Account.Role.STUDENT);
            recruiter=actor(Account.Role.RECRUITER);
            studentUser=id(api("GET","auth/me",null,student));
            recruiterUser=id(api("GET","auth/me",null,recruiter));
            long company=id(api("POST","recruiters/companies",companyForm(),recruiter));
            profile=prepareStudent(student);
            resume=resume(profile,true);
            jdbc.update("""
                    INSERT INTO job_postings(company_id,title,job_role,description,employment_type,location,
                      min_cgpa,status,application_deadline,published_at,created_at,updated_at)
                    VALUES (?,'M8','Engineer','Work','FULL_TIME','Campus',7,'PUBLISHED',
                      UTC_TIMESTAMP(3)+INTERVAL 1 DAY,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                    """,company);
            job=jdbc.queryForObject("SELECT id FROM job_postings WHERE company_id=?",Long.class,company);
            apply="students/jobs/"+job+"/applications";
            applicants="recruiters/jobs/"+job+"/applications";
        }

        long id(HttpResponse<String> response) {
            assertTrue(response.statusCode()/100==2,()->response.statusCode()+" "+response.request().uri().getPath());
            return json.readTree(response.body()).get("id").asLong();
        }

        long prepareStudent(String token) throws Exception {
            return id(api("PUT","students/me",Map.of("phone","9876543210","departmentId",1,"degree","BE",
                    "graduationYear",Year.now(ZoneId.of("Asia/Kolkata")).getValue()+1,
                    "cgpa",8,"tenthPercentage",80,"twelfthPercentage",85,"activeBacklogs",0),token));
        }

        long resume(long owner,boolean first) {
            String key="resumes/"+owner+"/"+UUID.randomUUID()+".pdf";
            jdbc.update("""
                    INSERT INTO resumes(student_id,original_file_name,storage_key,content_type,size_bytes,is_default,uploaded_at)
                    VALUES (?,'cv.pdf',?,'application/pdf',16,?,UTC_TIMESTAMP(3))
                    """,owner,key,first);
            return jdbc.queryForObject("SELECT id FROM resumes WHERE storage_key=?",Long.class,key);
        }

        long submit() throws Exception {
            var result=api("POST",apply,null,student);
            assertEquals(201,result.statusCode());
            return id(result);
        }

        HttpResponse<String> change(long app,String status) throws Exception {
            return api("PATCH",REVIEW+app+"/status",Map.of("status",status,"note","Decision"),recruiter);
        }

        int count(String sql,Object... args) {
            return jdbc.queryForObject("SELECT COUNT(*) FROM "+sql,Integer.class,args);
        }

        int notices(long user,String type,String related,long id) {
            return count("notifications WHERE user_id=? AND type=? AND related_type=? AND related_id=?",user,type,related,id);
        }

        void interview(long app) {
            jdbc.update("""
                    INSERT INTO interviews(application_id,round_number,round_name,scheduled_at,mode,venue,created_by,created_at,updated_at)
                    VALUES (?,1,'Round',UTC_TIMESTAMP(3),'OFFLINE','Room',?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                    """,app,recruiterUser);
        }

        @Test void defaultResumeInitialHistoryAndNotifications() throws Exception {
            long app=submit();
            assertEquals(1,count("""
                    applications a JOIN application_status_history h ON h.application_id=a.id
                    WHERE a.id=? AND a.resume_id=? AND a.status='APPLIED' AND a.version=0
                    AND h.from_status IS NULL AND h.to_status='APPLIED' AND h.changed_by=? AND h.changed_at=a.applied_at
                    """,app,resume,studentUser));
            for (long user:List.of(studentUser,recruiterUser))
                assertEquals(1,notices(user,"APPLICATION_SUBMITTED","APPLICATION",app));
            error(api("POST",apply,Map.of(),student),409,"DUPLICATE_APPLICATION");
            assertEquals(1,count("application_status_history WHERE application_id=?",app));
            error(api("DELETE","students/me/resumes/"+resume,null,student),422,"RESUME_IN_USE");
        }

        @Test void t01SubmissionChecksCurrentStateAndResumeOwnership() throws Exception {
            String another=actor(Account.Role.STUDENT);
            error(api("POST",apply,null,another),422,"PROFILE_INCOMPLETE");
            long other=prepareStudent(another);
            error(api("POST",apply,null,another),422,"NO_RESUME");
            error(api("POST",apply,Map.of("resumeId",resume),another),404,"NOT_FOUND");
            assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->jdbc.update("""
                    INSERT INTO applications(student_id,job_id,resume_id,applied_at,updated_at)
                    VALUES (?,?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                    """,other,job,resume));
            jdbc.update("UPDATE student_profiles SET cgpa=6 WHERE id=?",profile);
            error(api("POST",apply,null,student),422,"NOT_ELIGIBLE");
            jdbc.update("UPDATE job_postings SET status='CLOSED' WHERE id=?",job);
            error(api("POST",apply,null,student),422,"JOB_NOT_OPEN");
            assertEquals(0,count("applications WHERE job_id=?",job));
        }

        @Test void authorizationFiltersAndLimitedProjection() throws Exception {
            long selected=resume(profile,false);
            long app=id(api("POST",apply,Map.of("resumeId",selected),student));
            String detail=MINE+"/"+app;
            String other=actor(Account.Role.RECRUITER);
            String stranger=actor(Account.Role.STUDENT);
            error(send(request("POST","/api/"+apply,null)),401,"UNAUTHENTICATED");
            error(api("POST",apply,null,recruiter),403,"FORBIDDEN");
            error(api("GET",applicants,null,student),403,"FORBIDDEN");
            error(api("GET",detail,null,stranger),404,"NOT_FOUND");
            error(api("POST",detail+"/withdraw",null,stranger),404,"NOT_FOUND");
            error(api("GET",applicants,null,other),404,"NOT_FOUND");
            error(api("GET",REVIEW+app,null,other),404,"NOT_FOUND");
            error(api("PATCH",REVIEW+app+"/status",Map.of("status","REJECTED"),other),404,"NOT_FOUND");
            assertEquals(0,json.readTree(api("GET",MINE,null,stranger).body()).get("totalElements").asInt());
            for (String route : List.of(MINE,applicants)) {
                String token=route.equals(MINE)?student:recruiter;
                assertEquals(0,json.readTree(api("GET",route+"?status=REJECTED",null,token).body()).get("totalElements").asInt());
                var page=json.readTree(api("GET",route+"?status=APPLIED&size=1",null,token).body());
                assertEquals(app,page.at("/content/0/id").asLong());
                if (route.equals(applicants)) assertLimited(page.at("/content/0"));
            }
            var result=json.readTree(api("GET",REVIEW+app,null,recruiter).body());
            assertLimited(result);
            assertEquals(selected,result.get("resumeId").asLong());
            assertEquals("APPLIED",result.at("/history/0/toStatus").asString());
            assertEquals(app,id(api("GET",detail,null,student)));
        }

        void assertLimited(JsonNode view) {
            assertEquals(Set.of("fullName","email","phone","departmentName","degree","graduationYear","cgpa",
                    "tenthPercentage","twelfthPercentage","activeBacklogs","skills","academicVerified"),
                    view.get("student").propertyNames());
            for (String key:List.of("userId","studentId","registrationNumber","verifiedBy","verifiedAt","changedBy",
                    "createdBy","createdAt","updatedAt","storageKey","active","notifications","refreshTokens"))
                assertFalse(view.toString().contains("\""+key+"\""),key);
        }

        @Test void recruiterChangesHistoryAndOpenInterviewRules() throws Exception {
            long app=submit();
            for (String invalid:List.of("INTERVIEW_SCHEDULED","WITHDRAWN","SELECTED"))
                error(change(app,invalid),409,"INVALID_STATUS_TRANSITION");
            for (String status:List.of("UNDER_REVIEW","SHORTLISTED","REJECTED")) {
                assertEquals(200,change(app,status).statusCode());
                assertEquals(1,count("application_status_history WHERE application_id=? AND to_status=? AND changed_by=? AND note='Decision'",
                        app,status,recruiterUser));
            }
            assertEquals(3,notices(studentUser,"APPLICATION_STATUS_CHANGED","APPLICATION",app));
            error(change(app,"SHORTLISTED"),409,"INVALID_STATUS_TRANSITION");
            error(api("POST",MINE+"/"+app+"/withdraw",null,student),409,"INVALID_STATUS_TRANSITION");
        }

        @Test void selectionRequiresAllInterviewsClosed() throws Exception {
            long app=submit();
            jdbc.update("UPDATE applications SET status='INTERVIEW_SCHEDULED' WHERE id=?",app);
            interview(app);
            for (String status:List.of("SELECTED","NOT_SELECTED")) error(change(app,status),409,"OPEN_INTERVIEWS");
            jdbc.update("UPDATE interviews SET status='COMPLETED' WHERE application_id=?",app);
            assertEquals(200,change(app,"SELECTED").statusCode());
            assertEquals(1,count("application_status_history WHERE application_id=? AND to_status='SELECTED' AND changed_by=?",app,recruiterUser));
            assertEquals("COMPLETED",json.readTree(api("GET",MINE+"/"+app,null,student).body()).at("/interviews/0/status").asString());
        }

        @Test void t08WithdrawalCancelsInterviewsAndPreventsReapplication() throws Exception {
            long app=submit();
            jdbc.update("UPDATE applications SET status='INTERVIEW_SCHEDULED' WHERE id=?",app);
            interview(app);
            assertEquals(200,api("POST",MINE+"/"+app+"/withdraw",null,student).statusCode());
            assertEquals(1,count("interviews WHERE application_id=? AND status='CANCELLED'",app));
            assertEquals(1,count("application_status_history WHERE application_id=? AND to_status='WITHDRAWN' AND changed_by=?",app,studentUser));
            assertEquals(1,notices(recruiterUser,"APPLICATION_WITHDRAWN","APPLICATION",app));
            assertEquals(0,notices(studentUser,"APPLICATION_STATUS_CHANGED","APPLICATION",app));
            error(api("POST",apply,null,student),409,"DUPLICATE_APPLICATION");
            assertEquals("WITHDRAWN",field(api("GET",REVIEW+app,null,recruiter),"status"));
        }

        @Test void cancellationRejectsOnlyOpenApplications() throws Exception {
            long app=submit();
            jdbc.update("UPDATE applications SET status='INTERVIEW_SCHEDULED' WHERE id=?",app);
            interview(app);
            String other=actor(Account.Role.STUDENT);
            resume(prepareStudent(other),true);
            long finished=id(api("POST",apply,null,other));
            assertEquals(200,change(finished,"REJECTED").statusCode());
            assertEquals(200,api("PATCH","recruiters/jobs/"+job+"/status",Map.of("status","CANCELLED"),recruiter).statusCode());
            assertEquals(1,count("applications WHERE id=? AND status='REJECTED' AND version=1",app));
            assertEquals(1,count("application_status_history WHERE application_id=? AND changed_by IS NULL AND note='JOB_CANCELLED'",app));
            assertEquals(1,count("interviews WHERE application_id=? AND status='CANCELLED'",app));
            assertEquals(1,notices(studentUser,"JOB_CANCELLED","JOB",job));
            assertEquals(1,notices(studentUser,"APPLICATION_STATUS_CHANGED","APPLICATION",app));
            assertEquals(1,count("notifications WHERE type='JOB_CANCELLED' AND related_id=?",job));
            assertEquals(2,count("application_status_history WHERE application_id=?",finished));
        }

        List<HttpResponse<String>> race(HttpRequest a,HttpRequest b) throws Exception {
            var gate=new CyclicBarrier(2);
            try (var tasks=Executors.newFixedThreadPool(2)) {
                var left=tasks.submit(()->{ gate.await(5,TimeUnit.SECONDS); return send(a); });
                var right=tasks.submit(()->{ gate.await(5,TimeUnit.SECONDS); return send(b); });
                return List.of(left.get(30,TimeUnit.SECONDS),right.get(30,TimeUnit.SECONDS));
            }
        }

        long anotherJob() {
            String title=UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO job_postings(company_id,title,job_role,description,employment_type,location,
                      status,application_deadline,published_at,created_at,updated_at)
                    SELECT company_id,?,job_role,description,employment_type,location,
                      status,application_deadline,published_at,created_at,updated_at FROM job_postings WHERE id=?
                    """,title,job);
            return jdbc.queryForObject("SELECT id FROM job_postings WHERE title=?",Long.class,title);
        }

        @Test void everyPermittedStudentAndRecruiterChangeWritesOneHistoryRow() throws Exception {
            var transitions=Map.of("APPLIED",List.of("UNDER_REVIEW","SHORTLISTED","REJECTED","WITHDRAWN"),
                    "UNDER_REVIEW",List.of("SHORTLISTED","REJECTED","WITHDRAWN"),
                    "SHORTLISTED",List.of("REJECTED","WITHDRAWN"),
                    "INTERVIEW_SCHEDULED",List.of("SELECTED","NOT_SELECTED","WITHDRAWN"));
            for (var entry:transitions.entrySet()) for (String next:entry.getValue()) {
                long current=anotherJob();
                long app=id(api("POST","students/jobs/"+current+"/applications",null,student));
                jdbc.update("UPDATE applications SET status=? WHERE id=?",entry.getKey(),app);
                boolean withdrawal=next.equals("WITHDRAWN");
                var result=withdrawal ? api("POST",MINE+"/"+app+"/withdraw",null,student) : change(app,next);
                assertEquals(200,result.statusCode());
                assertEquals(next,field(result,"status"));
                assertEquals(1,count("""
                        application_status_history WHERE application_id=? AND from_status=? AND to_status=? AND changed_by=?
                        """,app,entry.getKey(),next,withdrawal?studentUser:recruiterUser));
                assertEquals(2,count("application_status_history WHERE application_id=?",app));
            }
        }

        @Test void t03CloseAndApplySerializeAcrossFiftyJobs() throws Exception {
            for (int round=0;round<50;round++) {
                long current=anotherJob();
                String route="students/jobs/"+current+"/applications";
                var results=race(request("POST","/api/"+route,null,"Authorization",student),
                        request("PATCH","/api/recruiters/jobs/"+current+"/status",Map.of("status","CLOSED"),"Authorization",recruiter));
                assertEquals(200,results.get(1).statusCode());
                boolean accepted=results.getFirst().statusCode()==201;
                if (!accepted) error(results.getFirst(),422,"JOB_NOT_OPEN");
                error(api("POST",route,null,student),422,"JOB_NOT_OPEN");
                assertEquals(accepted?1:0,count("applications WHERE job_id=?",current));
            }
        }

        @Test void t04EligibilityUsesProfileCommittedWhileSubmissionWaited() throws Exception {
            assertTrue(json.readTree(api("GET","students/jobs/"+job+"/eligibility",null,student).body()).get("eligible").asBoolean());
            var repo=context.getBean("profiles",Advised.class);
            var atProfile=new CountDownLatch(1);
            MethodInterceptor observe=call->{
                if (call.getMethod().getName().equals("lockOwn")) atProfile.countDown();
                return call.proceed();
            };
            repo.addAdvice(0,observe);
            try (var pool=Executors.newVirtualThreadPerTaskExecutor(); var db=jdbc.getDataSource().getConnection()) {
                db.setAutoCommit(false);
                try (var edit=db.prepareStatement("UPDATE student_profiles SET cgpa=6 WHERE id=?")) {
                    edit.setLong(1,profile);
                    assertEquals(1,edit.executeUpdate());
                    var pending=pool.submit(()->api("POST",apply,null,student));
                    assertTrue(atProfile.await(10,TimeUnit.SECONDS));
                    db.commit();
                    error(pending.get(10,TimeUnit.SECONDS),422,"NOT_ELIGIBLE");
                    assertEquals(0,count("applications WHERE job_id=?",job));
                } finally { db.rollback(); }
            } finally { repo.removeAdvice(observe); }
        }

        @Test void resumeDeleteAndApplyCannotLeaveDanglingReference() throws Exception {
            var results=race(request("POST","/api/"+apply,Map.of("resumeId",resume),"Authorization",student),
                    request("DELETE","/api/students/me/resumes/"+resume,null,"Authorization",student));
            if (results.getFirst().statusCode()==201) {
                error(results.getLast(),422,"RESUME_IN_USE");
                assertEquals(1,count("applications WHERE resume_id=?",resume));
            } else {
                error(results.getFirst(),404,"NOT_FOUND");
                assertEquals(204,results.getLast().statusCode());
                assertEquals(0,count("applications WHERE job_id=?",job));
            }
        }

        @Test void uniqueConstraintViolationMapsToDuplicateEvenIfPrecheckMisses() throws Exception {
            submit();
            var repo=context.getBean("applications",Advised.class);
            MethodInterceptor miss=call->call.getMethod().getName().equals("existsByStudentIdAndJobId") ? false : call.proceed();
            repo.addAdvice(0,miss);
            try {
                error(api("POST",apply,null,student),409,"DUPLICATE_APPLICATION");
                assertEquals(1,count("applications WHERE job_id=?",job));
            } finally { repo.removeAdvice(miss); }
        }

        @Test void failedNotificationDoesNotUndoSubmissionOrOtherRecipient() throws Exception {
            // Reject just one recipient in the disposable schema.
            jdbc.execute("ALTER TABLE notifications ADD CONSTRAINT reject_delivery CHECK (user_id <> "+studentUser+")");
            try {
                long app=submit();
                assertEquals(0,notices(studentUser,"APPLICATION_SUBMITTED","APPLICATION",app));
                assertEquals(1,notices(recruiterUser,"APPLICATION_SUBMITTED","APPLICATION",app));
                assertEquals(1,count("application_status_history WHERE application_id=?",app));
            } finally {
                jdbc.execute("ALTER TABLE notifications DROP CHECK reject_delivery");
            }
        }

        @Test void t11InactiveDepartmentDoesNotPreventApplying() throws Exception {
            long department=jdbc.queryForObject("SELECT department_id FROM student_profiles WHERE id=?",Long.class,profile);
            jdbc.update("INSERT INTO job_eligible_departments(job_id,department_id) VALUES(?,?)",job,department);
            jdbc.update("UPDATE departments SET active=false WHERE id=?",department);
            try {
                assertTrue(submit()>0);
            } finally {
                jdbc.update("UPDATE departments SET active=true WHERE id=?",department);
            }
        }

        @Test void allSevenEndpointsHaveAuthenticatedApiContracts() throws Exception {
            var paths=json.readTree(send(request("GET","/v3/api-docs",null)).body()).get("paths");
            for (var route:Map.of("students/jobs/{id}/applications","post",MINE,"get",MINE+"/{id}","get",
                    MINE+"/{id}/withdraw","post","recruiters/jobs/{id}/applications","get",
                    REVIEW+"{id}","get",REVIEW+"{id}/status","patch").entrySet()) {
                var op=paths.get("/api/"+route.getKey()).get(route.getValue());
                assertTrue(op.at("/security/0").has("bearerAuth"));
                assertTrue(op.get("responses").has("401"));
                assertTrue(op.get("responses").has("403"));
            }
        }

        @Test void simultaneousSubmissionsProduceOneApplication() throws Exception {
            var submit=request("POST","/api/"+apply,null,"Authorization",student);
            var results=race(submit,submit);
            assertEquals(List.of(201,409),results.stream().map(HttpResponse::statusCode).sorted().toList());
            error(results.stream().filter(r->r.statusCode()==409).findFirst().orElseThrow(),409,"DUPLICATE_APPLICATION");
            assertEquals(1,count("applications WHERE job_id=?",job));
            assertThrows(org.springframework.dao.DuplicateKeyException.class,()->jdbc.update("""
                    INSERT INTO applications(student_id,job_id,resume_id,applied_at,updated_at)
                    VALUES (?,?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                    """,profile,job,resume));
        }

        @Test void sharedJobAndExclusiveProfileRemainLockedUntilInsert() throws Exception {
            var repo=context.getBean("applications",Advised.class);
            var locked=new CountDownLatch(1);
            var release=new CountDownLatch(1);
            MethodInterceptor pause=call->{
                if (call.getMethod().getName().equals("saveAndFlush")) {
                    locked.countDown();
                    assertTrue(release.await(10,TimeUnit.SECONDS));
                }
                return call.proceed();
            };
            repo.addAdvice(0,pause);
            try (var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var pending=pool.submit(this::submit);
                try (var db=jdbc.getDataSource().getConnection(); var statement=db.createStatement()) {
                    assertTrue(locked.await(10,TimeUnit.SECONDS));
                    db.setAutoCommit(false);
                    try {
                        String jobRow="SELECT id FROM job_postings WHERE id="+job;
                        assertTrue(statement.executeQuery(jobRow+" FOR SHARE NOWAIT").next());
                        assertEquals(3572,assertThrows(SQLException.class,()->statement.executeQuery(jobRow+" FOR UPDATE NOWAIT")).getErrorCode());
                        assertEquals(3572,assertThrows(SQLException.class,()->statement.executeQuery(
                                "SELECT id FROM student_profiles WHERE id="+profile+" FOR SHARE NOWAIT")).getErrorCode());
                    } finally { db.rollback(); }
                } finally { release.countDown(); }
                assertTrue(pending.get(10,TimeUnit.SECONDS)>0);
            } finally { repo.removeAdvice(pause); }
        }

        @Test void simultaneousDecisionsDetectStaleVersion() throws Exception {
            long app=submit();
            var repo=context.getBean("applications",Advised.class);
            var ready=new CyclicBarrier(2);
            MethodInterceptor pause=call->{
                if (call.getMethod().getName().equals("lock")) ready.await(10,TimeUnit.SECONDS);
                return call.proceed();
            };
            repo.addAdvice(0,pause);
            try {
                String path="/api/"+REVIEW+app+"/status";
                var results=race(request("PATCH",path,Map.of("status","UNDER_REVIEW"),"Authorization",recruiter),
                        request("PATCH",path,Map.of("status","SHORTLISTED"),"Authorization",recruiter));
                assertEquals(List.of(200,409),results.stream().map(HttpResponse::statusCode).sorted().toList());
                error(results.stream().filter(r->r.statusCode()==409).findFirst().orElseThrow(),409,"CONCURRENT_MODIFICATION");
                assertEquals(2,count("application_status_history WHERE application_id=?",app));
                assertEquals(1,notices(studentUser,"APPLICATION_STATUS_CHANGED","APPLICATION",app));
            } finally { repo.removeAdvice(pause); }
        }

        @Test void oneRetryThenConflictWithNoPartialApplication() throws Exception {
            var repo=context.getBean("applications",Advised.class);
            var tries=new AtomicInteger();
            MethodInterceptor fail=call->{
                var result=call.proceed();
                if (call.getMethod().getName().equals("saveAndFlush")) {
                    tries.incrementAndGet();
                    throw new org.springframework.dao.CannotAcquireLockException("test lock failure");
                }
                return result;
            };
            repo.addAdvice(0,fail);
            try {
                error(api("POST",apply,null,student),409,"CONCURRENT_MODIFICATION");
                assertEquals(2,tries.get());
                assertEquals(0,count("applications WHERE job_id=?",job));
                assertEquals(0,count("notifications WHERE user_id=?",studentUser));
            } finally { repo.removeAdvice(fail); }
        }

        @Test void noNoticesEscapeWhenCommitFailsAfterHistoryAndEvents() throws Exception {
            var repo=context.getBean("applications",Advised.class);
            var inserted=new AtomicReference<Long>();
            MethodInterceptor reject=call->{
                Object result=call.proceed();
                if (call.getMethod().getName().equals("saveAndFlush")) {
                    inserted.set(jdbc.queryForObject("SELECT id FROM applications WHERE job_id=?",Long.class,job));
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void beforeCommit(boolean readOnly) {
                            assertEquals(1,count("application_status_history WHERE application_id=?",inserted.get()));
                            assertEquals(0,count("notifications WHERE related_type='APPLICATION' AND related_id=?",inserted.get()));
                            throw new IllegalStateException("Simulated commit failure");
                        }
                    });
                }
                return result;
            };
            repo.addAdvice(0,reject);
            try {
                error(api("POST",apply,null,student),500,"INTERNAL_ERROR");
                assertNotNull(inserted.get());
                assertEquals(0,count("applications WHERE job_id=?",job));
                assertEquals(0,count("application_status_history WHERE application_id=?",inserted.get()));
                assertEquals(0,count("notifications WHERE related_type='APPLICATION' AND related_id=?",inserted.get()));
            } finally { repo.removeAdvice(reject); }
        }
    }

    @Nested @Tag("m7")
    class ResumeHttpTest {
        static final String MINE="students/me/resumes";
        final byte[] pdf="%PDF-1.7\nsynthetic document".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        String student;
        long profile;
        @Autowired edu.campus.placement.service.storage.StorageService storage;
        @Autowired edu.campus.placement.core.ResumeCleanup cleanup;

        @BeforeEach void signIn() throws Exception {
            student=actor(Account.Role.STUDENT);
            profile=json.readTree(api("GET","students/me",null,student).body()).get("id").asLong();
        }

        HttpRequest upload(String token,String name,String type,byte[] data) {
            String boundary=UUID.randomUUID().toString();
            return HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+MINE))
                    .header("Authorization",token).header("Content-Type","multipart/form-data; boundary="+boundary)
                    .POST(HttpRequest.BodyPublishers.concat(
                        HttpRequest.BodyPublishers.ofString("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\""+name+
                                "\"\r\nContent-Type: "+type+"\r\nContent-Length: 5\r\n\r\n"),
                        HttpRequest.BodyPublishers.ofByteArray(data),
                        HttpRequest.BodyPublishers.ofString("\r\n--"+boundary+"--\r\n"))).build();
        }

        long add() throws Exception {
            var result=send(upload(student,"private.pdf","application/pdf",pdf));
            assertEquals(201,result.statusCode());
            assertFalse(result.body().contains("storageKey"));
            var body=json.readTree(result.body());
            assertEquals(pdf.length,body.get("sizeBytes").asInt());
            Instant.parse(body.get("uploadedAt").asString());
            return body.get("id").asLong();
        }

        String key(long id) {
            return jdbc.queryForObject("SELECT storage_key FROM resumes WHERE id=?",String.class,id);
        }

        List<Long> defaults() {
            return jdbc.queryForList("SELECT id FROM resumes WHERE student_id=? AND is_default",Long.class,profile);
        }

        @Test void listPromoteDeleteAndEnforceOwnership() throws Exception {
            long first=add(), second=add(), last=add();
            String firstKey=key(first);
            assertTrue(firstKey.startsWith("resumes/"+profile+"/"));
            assertTrue(storage.exists(firstKey));
            assertEquals(List.of(first),defaults());
            var page=json.readTree(api("GET",MINE+"?size=2&sort=id,asc",null,student).body());
            assertEquals(3,page.get("totalElements").asInt());
            assertEquals(2,page.get("content").size());
            assertTrue(page.at("/content/0/isDefault").asBoolean());
            assertFalse(page.toString().contains(firstKey));
            String other=actor(Account.Role.STUDENT);
            assertEquals(0,json.readTree(api("GET",MINE,null,other).body()).get("totalElements").asInt());
            error(api("DELETE",MINE+"/"+first,null,other),404,"NOT_FOUND");
            error(api("PATCH",MINE+"/"+second+"/default",null,other),404,"NOT_FOUND");
            error(send(upload(actor(Account.Role.RECRUITER),"cv.pdf","application/pdf",pdf)),403,"FORBIDDEN");
            assertEquals(200,api("PATCH",MINE+"/"+second+"/default",null,student).statusCode());
            assertEquals(List.of(second),defaults());
            assertEquals(204,api("DELETE",MINE+"/"+second,null,student).statusCode());
            assertEquals(List.of(last),defaults());
            assertEquals(204,api("DELETE",MINE+"/"+first,null,student).statusCode());
            assertFalse(storage.exists(firstKey));
            assertEquals(204,api("DELETE",MINE+"/"+last,null,student).statusCode());
            assertTrue(defaults().isEmpty());
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM resumes WHERE student_id=?",Integer.class,profile));
        }

        @Test void multipartBoundaryAndInvalidFiles() throws Exception {
            for (var request : List.of(upload(student,"cv.txt","application/pdf",pdf),
                    upload(student,"cv.pdf","text/plain",pdf),upload(student,"cv.pdf","application/pdf",new byte[9]))) {
                error(send(request),415,"UNSUPPORTED_FILE_TYPE");
            }
            error(send(upload(student,"../cv.pdf","application/pdf",pdf)),400,"VALIDATION_FAILED");
            error(send(upload(student,"cv.pdf","application/pdf",Arrays.copyOf(pdf,5242881))),413,"FILE_TOO_LARGE");
            assertTrue(defaults().isEmpty());
            var result=send(upload(student,"cv.PDF","application/pdf",Arrays.copyOf(pdf,5242880)));
            assertEquals(201,result.statusCode());
            assertEquals(5242880,json.readTree(result.body()).get("sizeBytes").asInt());
        }

        @Test void accessIsScopedToApplicationAndEveryAttemptIsAudited() throws Exception {
            long used=add(), other=add();
            String admin=actor(Account.Role.ADMIN), recruiter=actor(Account.Role.RECRUITER);
            var company=api("POST","recruiters/companies",companyForm(),recruiter);
            var job=api("POST","recruiters/jobs",Map.of("title","Developer","jobRole","Engineer","description","Java",
                    "employmentType","FULL_TIME","location","Campus","applicationDeadline",Instant.now().plusSeconds(86400).toString()),recruiter);
            long jobId=json.readTree(job.body()).get("id").asLong();
            assertEquals(200,api("PATCH","admin/companies/"+field(company,"id")+"/approval",Map.of("status","APPROVED"),admin).statusCode());
            assertEquals(200,api("PATCH","recruiters/jobs/"+jobId+"/status",Map.of("status","PUBLISHED"),recruiter).statusCode());
            jdbc.update("INSERT INTO applications(student_id,job_id,resume_id,applied_at,updated_at) VALUES (?,?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    profile,jobId,used);
            long application=jdbc.queryForObject("SELECT id FROM applications WHERE resume_id=?",Long.class,used);
            error(api("DELETE",MINE+"/"+used,null,student),422,"RESUME_IN_USE");
            assertTrue(storage.exists(key(used)));
            var logger=(Logger)LoggerFactory.getLogger("audit.resume");
            var events=new ListAppender<ILoggingEvent>();
            events.start();
            logger.addAppender(events);
            try {
                var ids=new HashSet<String>();
                String path="resumes/"+used+"/download";
                for (var token : List.of(student,admin,recruiter)) {
                    var result=api("GET",path,null,token);
                    assertEquals(200,result.statusCode());
                    assertEquals("application/pdf",result.headers().firstValue("Content-Type").orElseThrow());
                    assertArrayEquals(pdf,result.body().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    ids.add(result.headers().firstValue("X-Request-Id").orElseThrow());
                }
                for (var denied : List.of(api("GET",path,null,actor(Account.Role.STUDENT)),
                        api("GET",path,null,actor(Account.Role.RECRUITER)),api("GET","resumes/"+other+"/download",null,recruiter))) {
                    ids.add(error(denied,404,"NOT_FOUND").get("requestId").asString());
                }
                var anonymous=send(request("GET","/api/"+path,null));
                ids.add(error(anonymous,401,"UNAUTHENTICATED").get("requestId").asString());
                org.awaitility.Awaitility.await().until(() -> events.list.size()==7);
                var lines=events.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
                assertEquals(3,lines.stream().filter(l->l.contains("outcome=SUCCESS")).count());
                assertEquals(4,lines.stream().filter(l->l.contains("outcome=REFUSED")).count());
                assertTrue(lines.stream().anyMatch(l->l.contains("role=RECRUITER") && l.contains("applicationId="+application)));
                for (String id : ids) assertEquals(1,lines.stream().filter(l->l.contains("requestId="+id)).count());
                String log=String.join("\n",lines);
                assertFalse(log.contains("private.pdf") || log.contains("@") || log.contains(key(used)) || log.contains("synthetic document"));
            } finally {
                logger.detachAppender(events);
                events.stop();
            }
        }

        List<HttpResponse<String>> race(List<HttpRequest> requests) throws Exception {
            var gate=new CyclicBarrier(requests.size());
            try (var pool=Executors.newFixedThreadPool(requests.size())) {
                var tasks=requests.stream().map(req -> pool.submit(() -> {
                    gate.await(10,TimeUnit.SECONDS);
                    return send(req);
                })).toList();
                var results=new ArrayList<HttpResponse<String>>();
                for (var task:tasks) results.add(task.get(30,TimeUnit.SECONDS));
                return results;
            }
        }

        @Test void concurrentChangesRespectLimitAndDefaultMarker() throws Exception {
            long first=add(),second=add(),third=add();
            add();
            var results=race(List.of(upload(student,"a.pdf","application/pdf",pdf),upload(student,"b.pdf","application/pdf",pdf)));
            assertEquals(List.of(201,422),results.stream().map(HttpResponse::statusCode).sorted().toList());
            error(results.stream().filter(r->r.statusCode()==422).findFirst().orElseThrow(),422,"RESUME_LIMIT_REACHED");
            assertEquals(5,jdbc.queryForObject("SELECT COUNT(*) FROM resumes WHERE student_id=?",Integer.class,profile));
            assertEquals(List.of(first),defaults());
            String base="/api/"+MINE+"/";
            var changes=race(List.of(request("PATCH",base+second+"/default",null,"Authorization",student),
                    request("DELETE",base+first,null,"Authorization",student),
                    request("PATCH",base+third+"/default",null,"Authorization",student)));
            assertEquals(List.of(200,204,200),changes.stream().map(HttpResponse::statusCode).toList());
            assertEquals(1,defaults().size());
            assertTrue(Set.of(second,third).contains(defaults().getFirst()));
        }

        @Test void failedInsertCleansStoredFile() throws Exception {
            // Only the disposable test schema. Reject this student's INSERT after the storage write.
            jdbc.execute("ALTER TABLE resumes ADD CONSTRAINT reject_resume CHECK (student_id <> "+profile+")");
            try {
                var failure=send(upload(student,"cv.pdf","application/pdf",pdf));
                assertTrue(Set.of(409,500).contains(failure.statusCode()));
                assertTrue(java.nio.file.Files.isDirectory(resumeRoot.resolve("resumes/"+profile)));
                assertTrue(storage.listKeys("resumes/").stream().noneMatch(k->k.key().startsWith("resumes/"+profile+"/")));
                assertTrue(defaults().isEmpty());
            } finally {
                jdbc.execute("ALTER TABLE resumes DROP CHECK reject_resume");
            }
        }

        @Test void failureDuringCommitRemovesFlushedUpload(@Autowired ApplicationContext context) throws Exception {
            var repository=context.getBean("resumes",Advised.class);
            var stored=new AtomicReference<String>();
            MethodInterceptor failCommit=invocation -> {
                Object result=invocation.proceed();
                if (invocation.getMethod().getName().equals("saveAndFlush")) {
                    stored.set(jdbc.queryForObject("SELECT storage_key FROM resumes WHERE student_id=?",String.class,profile));
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void beforeCommit(boolean readOnly) {
                            throw new IllegalStateException("Simulated failure during commit");
                        }
                    });
                }
                return result;
            };
            repository.addAdvice(0,failCommit);
            try {
                error(send(upload(student,"cv.pdf","application/pdf",pdf)),500,"INTERNAL_ERROR");
                assertNotNull(stored.get());
                assertFalse(storage.exists(stored.get()));
                assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM resumes WHERE student_id=?",Integer.class,profile));
            } finally {
                repository.removeAdvice(failCommit);
            }
        }

        @Test void reconcileKeepsYoungAndReferencedFiles() throws Exception {
            String linked=key(add());
            String old="resumes/"+profile+"/"+UUID.randomUUID()+".pdf";
            String fresh="resumes/"+profile+"/"+UUID.randomUUID()+".pdf";
            for (String key : List.of(old,fresh))
                storage.store(key,new java.io.ByteArrayInputStream(pdf),pdf.length,"application/pdf");
            for (String key : List.of(linked,old))
                java.nio.file.Files.setLastModifiedTime(resumeRoot.resolve(key),
                        java.nio.file.attribute.FileTime.from(Instant.now().minusSeconds(90000)));
            cleanup.reconcile();
            assertTrue(storage.exists(linked));
            assertTrue(storage.exists(fresh));
            assertFalse(storage.exists(old));
        }

        @Test void documentsResumeEndpoints() throws Exception {
            var spec=json.readTree(send(request("GET","/v3/api-docs",null)).body());
            var paths=spec.get("paths");
            var mine=paths.get("/api/"+MINE);
            assertTrue(mine.has("get"));
            assertTrue(mine.at("/post/responses").has("413"));
            assertTrue(mine.at("/post/responses").has("415"));
            assertTrue(mine.at("/post/responses").has("422"));
            assertTrue(mine.at("/post/requestBody/content").has("multipart/form-data"));
            assertTrue(paths.get("/api/"+MINE+"/{id}").at("/delete/responses").has("422"));
            assertTrue(paths.get("/api/"+MINE+"/{id}/default").has("patch"));
            var download=paths.get("/api/resumes/{id}/download").get("get");
            assertTrue(download.at("/responses/200/content").has("application/pdf"));
            assertTrue(download.at("/security/0").has("bearerAuth"));
        }
    }

    @Nested @Tag("sensitiveLogging")
    class SensitiveLoggingTest {
        final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        final ListAppender<ILoggingEvent> capture = new ListAppender<>();

        @BeforeEach void startCapture() {
            capture.start();
            root.addAppender(capture);
        }

        @AfterEach void stopCapture() {
            root.detachAppender(capture);
            capture.stop();
        }

        void assertSafeConflict(HttpResponse<String> response, String code, String... submitted) {
            var body = error(response,409,code);
            String requestId = body.get("requestId").asString();
            UUID.fromString(requestId);
            var output = new StringBuilder();
            for (var event : capture.list) {
                output.append(event.getFormattedMessage()).append('\n');
                if (event.getThrowableProxy() != null)
                    output.append(ThrowableProxyUtil.asString(event.getThrowableProxy()));
            }
            String logs = output.toString();
            for (String value : submitted) {
                assertFalse(logs.contains(value), "Submitted value in log or exception chain");
                assertFalse(response.body().contains(value), "Submitted value in error response");
            }
            assertFalse(logs.contains("Duplicate entry"));
            assertTrue(logs.contains("code="+code+" requestId="+requestId));
        }

        @Test void jdbcDebugCannotAttachNestedDriverExceptions() {
            var logger = (Logger) LoggerFactory.getLogger("org.hibernate.orm.jdbc.error");
            Level previous = logger.getLevel();
            try {
                logger.setLevel(Level.DEBUG);
                var nested = new SQLException("synthetic driver detail");
                String diagnostic = "HHH000247: ErrorCode: 1213, SQLState: 40001";
                logger.debug(diagnostic,new IllegalStateException("wrapper",nested));
                logger.warn(diagnostic+"\n"+nested.getMessage());
                logger.warn(diagnostic);
                var events = capture.list.stream().filter(e -> e.getLoggerName().equals(logger.getName())).toList();
                assertEquals(1,events.size());
                assertTrue(diagnostic.equals(events.getFirst().getFormattedMessage()));
                assertNull(events.getFirst().getThrowableProxy());
            } finally {
                logger.setLevel(previous);
            }
        }

        @Test void duplicateEmailIsPrivate() throws Exception {
            String email = UUID.randomUUID()+"@example.test";
            assertEquals(201,post("register/student",registration(email)).statusCode());
            var retry = registration(email);
            assertSafeConflict(post("register/student",retry),"EMAIL_TAKEN",email,retry.get("registrationNumber"),PW);
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email=?",Integer.class,email));
            assertTrue(capture.list.stream().anyMatch(e -> e.getFormattedMessage().contains("ErrorCode: 1062, SQLState: 23000")));
        }

        @Test void duplicateRegistrationNumberRollsBackWithoutLoggingInput() throws Exception {
            var first = registration(UUID.randomUUID()+"@example.test");
            assertEquals(201,post("register/student",first).statusCode());
            String email = UUID.randomUUID()+"@example.test";
            var second = new HashMap<>(first);
            second.put("email",email);
            assertSafeConflict(post("register/student",second),"REGISTRATION_NUMBER_TAKEN",email,first.get("registrationNumber"),PW);
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email=?",Integer.class,email));
        }

        @Test void duplicateDepartmentIsPrivate() throws Exception {
            String admin = actor(Account.Role.ADMIN);
            String code = "D"+UUID.randomUUID().toString().substring(0,8);
            var form = Map.of("code",code,"name","Original");
            assertEquals(201,api("POST","admin/departments",form,admin).statusCode());
            var response = api("POST","admin/departments",Map.of("code",code,"name","Replacement"),admin);
            assertSafeConflict(response,"CONFLICT",code,admin.substring(7));
            assertEquals(List.of("Original"),jdbc.queryForList(
                    "SELECT name FROM departments WHERE code=?",String.class,code));
        }
    }

    @Test @Tag("m2Errors")
    void duplicateDepartmentCodeIsIndependentOfSubmittedText() throws Exception {
        String admin = actor(Account.Role.ADMIN);
        var form = Map.of("code","email","name","Test department");
        assertEquals(201,api("POST","admin/departments",form,admin).statusCode());
        var response = api("POST","admin/departments",Map.of("code","email","name","Replacement"),admin);
        var body = error(response,409,"CONFLICT");
        assertEquals("Record conflicts with existing data",body.get("message").asString());
        assertEquals(List.of("Test department"),jdbc.queryForList(
                "SELECT name FROM departments WHERE code=?",String.class,"email"));
    }

    @Test @Tag("m2Errors")
    void malformedDepartmentAndProfileBodiesAreRejectedWithoutEchoingInput() throws Exception {
        String admin = actor(Account.Role.ADMIN);
        String student = actor(Account.Role.STUDENT);
        var profile = json.readTree(api("GET","students/me",null,student).body());
        long id = profile.get("id").asLong();
        var before = jdbc.queryForMap("SELECT * FROM student_profiles WHERE id=?",id);
        int count = jdbc.queryForObject("SELECT COUNT(*) FROM departments",Integer.class);
        record Target(String method, String path, String token) {}
        for (var target : List.of(new Target("POST","admin/departments",admin),
                new Target("PUT","students/me",student),
                new Target("PATCH","admin/students/"+id+"/verification",admin))) {
            for (String payload : List.of("", "{\"privateMarker\":", "[]")) {
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/"+target.path()))
                        .header("Authorization",target.token()).header("Content-Type","application/json")
                        .method(target.method(),HttpRequest.BodyPublishers.ofString(payload)).build();
                var error = error(send(request),400,"VALIDATION_FAILED");
                assertEquals("Invalid JSON or unsupported field",error.get("message").asString());
                assertFalse(error.toString().contains("privateMarker"));
            }
        }
        var text = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/students/me"))
                .header("Authorization",student).header("Content-Type","text/plain")
                .PUT(HttpRequest.BodyPublishers.ofString("privateMarker")).build();
        error(send(text),415,"UNSUPPORTED_MEDIA_TYPE");
        assertEquals(count,jdbc.queryForObject("SELECT COUNT(*) FROM departments",Integer.class));
        assertEquals(before,jdbc.queryForMap("SELECT * FROM student_profiles WHERE id=?",id));
    }

    @Nested
    @Tag("departments")
    class DepartmentRegressionTest {
        static final String ADMIN_PATH = "admin/departments";
        String admin;

        @BeforeEach
        void signIn() throws Exception {
            admin = actor(Account.Role.ADMIN);
        }

        JsonNode expect(HttpResponse<String> response, int status) {
            assertEquals(status, response.statusCode());
            return json.readTree(response.body());
        }

        long create(String code, String name) throws Exception {
            var body = expect(api("POST", ADMIN_PATH, Map.of("code",code,"name",name), admin), 201);
            assertEquals(code, body.get("code").asString());
            assertEquals(name, body.get("name").asString());
            assertTrue(body.get("active").asBoolean());
            return body.get("id").asLong();
        }

        void setActive(long id, boolean active) throws Exception {
            var body = expect(api("PATCH", ADMIN_PATH+"/"+id+"/active", Map.of("active",active), admin), 200);
            assertEquals(id, body.get("id").asLong());
            assertEquals(active, body.get("active").asBoolean());
        }

        Optional<JsonNode> find(JsonNode page, long id) {
            return page.get("content").values().stream().filter(row -> row.get("id").asLong() == id).findFirst();
        }

        @Test void publicListPaginatesAndSortsActiveDepartments() throws Exception {
            var defaults = expect(send(request("GET","/api/departments",null)), 200);
            assertEquals(0, defaults.get("page").asInt());
            assertEquals(20, defaults.get("size").asInt());
            var codes = jdbc.queryForList("SELECT code FROM departments WHERE active ORDER BY code DESC", String.class);
            var page = expect(send(request("GET","/api/departments?page=1&size=3&sort=code,desc",null)), 200);
            assertEquals(1, page.get("page").asInt());
            assertEquals(3, page.get("size").asInt());
            assertEquals(codes.size(), page.get("totalElements").asInt());
            assertEquals(Math.ceilDiv(codes.size(),3), page.get("totalPages").asInt());
            assertEquals(codes.subList(3,6), page.get("content").values().stream().map(row -> row.get("code").asString()).toList());
        }

        @Test void adminCreatesRenamesAndRejectsDuplicateCode() throws Exception {
            String code = "D".repeat(20);
            long id = create(code, "A".repeat(100));
            expect(api("POST", ADMIN_PATH, Map.of("code",code,"name","Duplicate"), admin), 409);
            expect(api("PUT", ADMIN_PATH+"/"+id, Map.of("name","Renamed"), admin), 200);
            var saved = find(expect(api("GET", ADMIN_PATH+"?size=100", null, admin), 200), id).orElseThrow();
            assertEquals(code, saved.get("code").asString());
            assertEquals("Renamed", saved.get("name").asString());
            assertTrue(saved.get("active").asBoolean());
        }

        @Test void t11InactiveDepartmentVisibleOnlyToAdminsUntilReactivated() throws Exception {
            long id = create("VIS","Visibility");
            String student = actor(Account.Role.STUDENT);
            String path = "departments?size=100";
            assertTrue(find(expect(api("GET",path,null,student),200),id).isPresent());
            setActive(id,false);
            var anonymous = expect(send(request("GET","/api/"+path,null)),200);
            var visible = expect(api("GET",path,null,student),200);
            assertEquals(anonymous, visible);
            assertTrue(find(visible,id).isEmpty());
            for (var row : visible.get("content")) assertTrue(row.get("active").asBoolean());
            var all = expect(api("GET",ADMIN_PATH+"?size=100",null,admin),200);
            assertFalse(find(all,id).orElseThrow().get("active").asBoolean());
            setActive(id,true);
            assertTrue(find(expect(api("GET",path,null,student),200),id).isPresent());
        }

        @Test @Tag("m2Errors") void adminEndpointsRequireAuthenticationAndAdminRole() throws Exception {
            long id = create("AUTHZ","Protected");
            String student = actor(Account.Role.STUDENT);
            String recruiter = actor(Account.Role.RECRUITER);
            record Operation(String method, String path, Map<String,?> body) {}
            for (var op : List.of(
                    new Operation("GET",ADMIN_PATH,null),
                    new Operation("POST",ADMIN_PATH,Map.of("code","DENIED","name","Denied")),
                    new Operation("PUT",ADMIN_PATH+"/"+id,Map.of("name","Changed")),
                    new Operation("PATCH",ADMIN_PATH+"/"+id+"/active",Map.of("active",false)))) {
                error(send(request(op.method(),"/api/"+op.path(),op.body())),401,"UNAUTHENTICATED");
                error(api(op.method(),op.path(),op.body(),"Bearer invalid"),401,"UNAUTHENTICATED");
                for (String token : List.of(student,recruiter)) {
                    error(api(op.method(),op.path(),op.body(),token),403,"FORBIDDEN");
                }
            }
            var all = expect(api("GET",ADMIN_PATH+"?size=100",null,admin),200);
            var saved = find(all,id).orElseThrow();
            assertTrue(saved.get("active").asBoolean());
            assertEquals("Protected", saved.get("name").asString());
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM departments WHERE code='DENIED'",Integer.class));
        }

        @Test @Tag("m2Errors") void rejectsInvalidDepartmentFieldsWithoutChangingState() throws Exception {
            long id = create("VALID","Valid");
            String path = ADMIN_PATH+"/"+id;
            for (var body : List.of(Map.of("name","Missing code"),Map.of("code"," "),
                    Map.of("code"," ","name","Blank code"),Map.of("code","X".repeat(21),"name","Long code"),
                    Map.of("code","NONAME"),Map.of("code","BLANK","name"," "),Map.of("code","LONG","name","X".repeat(101)))) {
                error(api("POST",ADMIN_PATH,body,admin),400,"VALIDATION_FAILED");
            }
            for (var body : List.of(Map.<String,String>of(),Map.of("name"," "),Map.of("name","X".repeat(101)))) {
                error(api("PUT",path,body,admin),400,"VALIDATION_FAILED");
            }
            error(api("PATCH",path+"/active",Map.of(),admin),400,"VALIDATION_FAILED");
            error(api("PATCH",path+"/active",Map.of("active","invalid"),admin),400,"VALIDATION_FAILED");
            var saved = find(expect(api("GET",ADMIN_PATH+"?size=100",null,admin),200),id).orElseThrow();
            assertTrue(saved.get("active").asBoolean());
            assertEquals("Valid", saved.get("name").asString());
        }

        @Test @Tag("m2Errors") void distinguishesMalformedIdsFromMissingDepartments() throws Exception {
            for (String method : List.of("PUT","PATCH")) {
                boolean rename = method.equals("PUT");
                String suffix = rename ? "" : "/active";
                Map<String,?> body = rename ? Map.of("name","Renamed") : Map.of("active",false);
                error(api(method,ADMIN_PATH+"/invalid"+suffix,body,admin),400,"VALIDATION_FAILED");
                error(api(method,ADMIN_PATH+"/"+Long.MAX_VALUE+suffix,body,admin),404,"NOT_FOUND");
            }
            error(api("PUT","students/me",Map.of("departmentId",Long.MAX_VALUE),actor(Account.Role.STUDENT)),
                    400,"VALIDATION_FAILED");
        }

        @Test void rejectsInvalidPaginationOnBothLists() throws Exception {
            for (String query : List.of("?page=-1","?size=0","?size=101","?sort=name,invalid")) {
                error(send(request("GET","/api/departments"+query,null)),400,"VALIDATION_FAILED");
                error(api("GET",ADMIN_PATH+query,null,admin),400,"VALIDATION_FAILED");
            }
        }

        @Test void t11PreservesExistingProfileJobAndEligibilityButBlocksNewSelections() throws Exception {
            long id = create("KEEP","Existing assignments");
            String student = actor(Account.Role.STUDENT);
            String recruiter = actor(Account.Role.RECRUITER);
            var profile = new HashMap<String,Object>(Map.of("phone","9876543210","departmentId",id,"degree","BE",
                    "graduationYear",java.time.Year.now().getValue()+1,"cgpa",8,"tenthPercentage",80,
                    "twelfthPercentage",85,"activeBacklogs",0));
            expect(api("PUT","students/me",profile,student),200);
            var company = expect(api("POST","recruiters/companies",companyForm(),recruiter),201);
            expect(api("PATCH","admin/companies/"+company.get("id").asLong()+"/approval",Map.of("status","APPROVED"),admin),200);
            var job = new HashMap<String,Object>(Map.of("title","Campus role","jobRole","Engineer","description","Department test",
                    "employmentType","FULL_TIME","location","Campus","eligibleDepartmentIds",List.of(id),
                    "applicationDeadline",java.time.Instant.now().plusSeconds(86400).toString()));
            var draft = expect(api("POST","recruiters/jobs",job,recruiter),201);
            long jobId = draft.get("id").asLong();
            String path = "recruiters/jobs/"+jobId;
            expect(api("PATCH",path+"/status",Map.of("status","PUBLISHED"),recruiter),200);
            String preview = "students/jobs/"+jobId+"/eligibility";
            var before = expect(api("GET",preview,null,student),200);
            assertTrue(before.get("eligible").asBoolean());

            setActive(id,false);
            profile.put("skills","Java");
            expect(api("PUT","students/me",profile,student),200);
            var saved = expect(api("GET","students/me",null,student),200);
            assertEquals(id,saved.get("departmentId").asLong());
            assertEquals("Java",saved.get("skills").asString());
            job.put("title","Updated campus role");
            expect(api("PUT",path,job,recruiter),200);
            var retained = expect(api("GET",path,null,recruiter),200);
            assertEquals(List.of(id),retained.get("eligibleDepartmentIds").values().stream().map(JsonNode::asLong).toList());
            assertEquals(before,expect(api("GET",preview,null,student),200));
            error(api("PUT","students/me",profile,actor(Account.Role.STUDENT)),400,"VALIDATION_FAILED");
            error(api("POST","recruiters/jobs",job,recruiter),400,"VALIDATION_FAILED");
        }
    }

    @Nested
    @Tag("profiles")
    class StudentProfileRegressionTest {
        static final String ME = "students/me";
        final int year = Year.now(ZoneId.of("Asia/Kolkata")).getValue();
        final String email = UUID.randomUUID()+"@example.test";
        final Map<String,String> signup = registration(email);
        String student;
        long userId;
        long profileId;

        @BeforeEach void registerStudent() throws Exception {
            userId = expect(post("register/student", signup), 201).get("id").asLong();
            student = "Bearer " + field(post("login", Map.of("email",email,"password",PW)), "accessToken");
            profileId = jdbc.queryForObject("SELECT id FROM student_profiles WHERE user_id=?", Long.class, userId);
        }

        JsonNode expect(HttpResponse<String> response, int status) {
            assertEquals(status, response.statusCode(), response.request().uri().getPath());
            return json.readTree(response.body());
        }

        long department(String code) {
            return jdbc.queryForObject("SELECT id FROM departments WHERE code=? AND active", Long.class, code);
        }

        Map<String,Object> complete() {
            return new HashMap<>(Map.of("phone","9876543210", "degree","BE", "departmentId",department("CSE"),
                    "graduationYear",year+1, "cgpa",8.5, "tenthPercentage",87, "twelfthPercentage",92.5,
                    "activeBacklogs",0));
        }

        JsonNode save(Map<String,?> form) throws Exception {
            return expect(api("PUT", ME, form, student), 200);
        }

        JsonNode read(String token) throws Exception {
            return expect(api("GET", ME, null, token), 200);
        }

        Map<String,Object> row() {
            return jdbc.queryForMap("SELECT * FROM student_profiles WHERE id=?", profileId);
        }

        String verification(long id) {
            return "admin/students/"+id+"/verification";
        }

        void verify(String admin, boolean value) throws Exception {
            var result = expect(api("PATCH", verification(profileId), Map.of("academicVerified",value), admin), 200);
            assertEquals(profileId, result.get("id").asLong());
            assertEquals(value, result.get("academicVerified").asBoolean());
            assertEquals(value, jdbc.queryForObject("SELECT academic_verified FROM student_profiles WHERE id=?",
                    Boolean.class, profileId));
        }

        void assertUnverified() throws Exception {
            var profile = read(student);
            assertFalse(profile.get("academicVerified").asBoolean());
            var stored = row();
            assertNull(stored.get("verified_by"));
            assertNull(stored.get("verified_at"));
            assertFalse(jdbc.queryForObject("SELECT academic_verified FROM student_profiles WHERE id=?", Boolean.class, profileId));
        }

        @Test void registrationCreatesAnIncompleteProfileWithAccountIdentity() throws Exception {
            var profile = read(student);
            assertEquals(profileId, profile.get("id").asLong());
            assertEquals(userId, profile.get("userId").asLong());
            assertEquals(email, profile.get("email").asString());
            assertEquals(signup.get("fullName"), profile.get("fullName").asString());
            assertEquals(signup.get("registrationNumber"), profile.get("registrationNumber").asString());
            assertFalse(profile.get("complete").asBoolean());
            assertUnverified();
        }

        @Test void registrationRequiresUniqueRegistrationNumber() throws Exception {
            String other = UUID.randomUUID()+"@example.test";
            var form = new HashMap<>(registration(other));
            form.remove("registrationNumber");
            error(post("register/student",form),400,"VALIDATION_FAILED");
            form.put("registrationNumber",signup.get("registrationNumber"));
            error(post("register/student",form),409,"REGISTRATION_NUMBER_TAKEN");
            assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email=?",Integer.class,other));
        }

        @Test void studentIdentityComesFromAuthenticatedAccount() throws Exception {
            var other = actor(Account.Role.STUDENT);
            var original = read(other);
            long otherId = original.get("id").asLong();
            assertNotEquals(profileId, otherId);
            save(complete());
            assertEquals(original, read(other));
            var attempt = api("GET",ME+"?id="+otherId+"&userId="+original.get("userId").asLong(),null,student);
            assertEquals(profileId, expect(attempt,200).get("id").asLong());
            assertTrue(read(student).get("complete").asBoolean());
            assertNull(jdbc.queryForMap("SELECT degree FROM student_profiles WHERE id=?",otherId).get("degree"));
        }

        @Test void validUpdatePersistsFieldsAndAuditTimestamps() throws Exception {
            var initial = row();
            var form = complete();
            form.put("skills","Java,SQL");
            assertTrue(save(form).get("complete").asBoolean());
            var profile = read(student);
            var stored = row();
            assertEquals(initial.get("created_at"), stored.get("created_at"));
            assertNotNull(stored.get("created_at"));
            assertTrue(
                jdbc.queryForObject("SELECT updated_at >= created_at FROM student_profiles WHERE id=?", Boolean.class, profileId),
                "created_at=" + stored.get("created_at") + ", updated_at=" + stored.get("updated_at")
            );
            assertEquals(userId,stored.get("user_id"));
            assertEquals(signup.get("registrationNumber"),stored.get("registration_number"));
            for (String key : List.of("degree","phone","skills")) {
                assertEquals(form.get(key),profile.get(key).asString());
                assertEquals(form.get(key),stored.get(key));
            }
            var columns = Map.of("departmentId","department_id","graduationYear","graduation_year","cgpa","cgpa",
                    "tenthPercentage","tenth_percentage","twelfthPercentage","twelfth_percentage","activeBacklogs","active_backlogs");
            columns.forEach((key,column) -> {
                double expected = ((Number) form.get(key)).doubleValue();
                assertEquals(expected,profile.get(key).asDouble(),key);
                assertEquals(expected,((Number) stored.get(column)).doubleValue(),column);
            });
        }

        @Test void eachOfEightFieldsIsRequiredForCompletenessButSkillsAreOptional() throws Exception {
            var full = complete();
            for (String key : full.keySet()) {
                var partial = new HashMap<>(full);
                partial.remove(key);
                assertFalse(save(partial).get("complete").asBoolean(),key);
                assertFalse(read(student).get("complete").asBoolean(),key);
            }
            assertTrue(save(full).get("complete").asBoolean());
            assertUnverified();
        }

        @Test void inclusiveAcademicAndTextLimitsAreAccepted() throws Exception {
            var form = complete();
            form.putAll(Map.of("phone","+919876543210","degree","D".repeat(100),"skills","s".repeat(2000),
                    "graduationYear",year,"cgpa",0,"tenthPercentage",0,"twelfthPercentage",0));
            assertTrue(save(form).get("complete").asBoolean());
            form.putAll(Map.of("graduationYear",year+8,"cgpa",10,"tenthPercentage",100,"twelfthPercentage",100));
            assertTrue(save(form).get("complete").asBoolean());
            assertEquals(year+8,read(student).get("graduationYear").asInt());
        }

        @Test void invalidFieldsLeaveTheStoredProfileIntact() throws Exception {
            var valid = complete();
            save(valid);
            var original = row();
            Map<String,List<?>> invalid = Map.of(
                    "phone",List.of("123","98765432101","letters"),
                    "degree",List.of("D".repeat(101)), "skills",List.of("s".repeat(2001)),
                    "graduationYear",List.of(year-1,year+9), "activeBacklogs",List.of(-1),
                    "cgpa",List.of(-0.01,10.01,8.123), "tenthPercentage",List.of(-0.01,100.01,80.123),
                    "twelfthPercentage",List.of(-0.01,100.01,90.123), "departmentId",List.of(Long.MAX_VALUE));
            for (var entry : invalid.entrySet()) {
                for (Object value : entry.getValue()) {
                    var form = new HashMap<>(valid);
                    form.put(entry.getKey(),value);
                    var response = api("PUT",ME,form,student);
                    error(response,400,"VALIDATION_FAILED");
                    assertEquals(entry.getKey(),json.readTree(response.body()).get("fieldErrors").get(0).get("field").asString());
                    assertEquals(original,row(),entry.getKey());
                }
            }
        }

        @Test void rejectsFractionalActiveBacklogs() throws Exception {
            var form = complete();
            form.put("activeBacklogs",1.5);
            var response = api("PUT",ME,form,student);
            assertAll(() -> error(response,400,"VALIDATION_FAILED"), () -> assertNull(row().get("active_backlogs")));
        }

        @Test void invalidBacklogsPreserveVerifiedProfileAndAuditFields() throws Exception {
            var form = complete();
            save(form);
            verify(actor(Account.Role.ADMIN),true);
            var original = row();
            assertNotNull(original.get("verified_at"));
            assertNotNull(original.get("verified_by"));
            form.put("skills","Must not be persisted");
            for (Object value : List.of(1.5, 0.5, -1.5, "1.5", -1, Short.MAX_VALUE + 1)) {
                form.put("activeBacklogs",value);
                var response = api("PUT",ME,form,student);
                assertAll("activeBacklogs="+value,
                        () -> error(response,400,"VALIDATION_FAILED"),
                        () -> assertEquals(original,row()));
            }
        }

        @Test void backlogCountAcceptsSignedSmallintLimitsAndExplicitNull() throws Exception {
            var form = complete();
            for (int count : new int[]{0, 1, Short.MAX_VALUE}) {
                form.put("activeBacklogs",count);
                var result = save(form);
                assertEquals(count,result.get("activeBacklogs").asInt());
                assertTrue(result.get("complete").asBoolean());
                assertEquals(count,((Number) row().get("active_backlogs")).intValue());
            }
            form.put("activeBacklogs",null);
            assertFalse(save(form).get("complete").asBoolean());
            assertNull(row().get("active_backlogs"));
        }

        record Audit(Instant created, Instant updated, Long verifier, Instant verified) {}

        Audit audit() {
            return jdbc.queryForObject("""
                    SELECT created_at, updated_at, verified_by, verified_at FROM student_profiles WHERE id=?
                    """, (rs, index) -> {
                var verified = rs.getObject("verified_at", LocalDateTime.class);
                return new Audit(rs.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        rs.getObject("updated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        rs.getObject("verified_by", Long.class), verified == null ? null : verified.toInstant(ZoneOffset.UTC));
            }, profileId);
        }

        // Separate successive writes by a stored DATETIME(3) tick, even on a fast local server.
        Instant nextWrite(Audit before) {
            org.awaitility.Awaitility.await().pollDelay(java.time.Duration.ZERO)
                    .pollInterval(java.time.Duration.ofMillis(1)).atMost(java.time.Duration.ofSeconds(2))
                    .until(() -> Instant.now().toEpochMilli() > before.updated().toEpochMilli() + 1);
            return Instant.now();
        }

        Audit assertUpdated(Audit before, Instant start) {
            var after = audit();
            assertEquals(before.created(), after.created());
            assertTrue(after.updated().isAfter(before.updated()));
            // Database storage can round or truncate the application's sub-millisecond precision.
            assertFalse(after.updated().isBefore(start.minusMillis(1)));
            assertFalse(after.updated().isAfter(Instant.now().plusMillis(1)));
            return after;
        }

        @Test @Tag("academicAudit")
        void administratorVerifiesByProfileIdAndClearsAuditOnRevocation() throws Exception {
            String admin = actor(Account.Role.ADMIN);
            long adminId = expect(api("GET","auth/me",null,admin),200).get("id").asLong();
            save(complete());
            verify(admin,true);
            var stored = row();
            assertEquals(adminId,stored.get("verified_by"));
            assertNotNull(stored.get("verified_at"));
            var profile = read(student);
            assertEquals(adminId,profile.get("verifiedBy").asLong());
            assertTrue(profile.get("academicVerified").asBoolean());
            var before = audit();
            var start = nextWrite(before);
            verify(admin,false);
            assertUnverified();
            assertUpdated(before,start);
        }

        @Test @Tag("academicAudit")
        void reVerificationAfterAcademicEditRecordsNewAdministratorAndUtcTime() throws Exception {
            var form = complete();
            save(form);
            var first = actor(Account.Role.ADMIN);
            var second = actor(Account.Role.ADMIN);
            var previous = audit();
            for (String admin : List.of(first,second)) {
                long adminId = expect(api("GET","auth/me",null,admin),200).get("id").asLong();
                var before = audit();
                var start = nextWrite(before);
                verify(admin,true);
                var after = assertUpdated(before,start);
                assertEquals(adminId,after.verifier());
                assertNotEquals(previous.verifier(),after.verifier());
                assertNotNull(after.verified());
                assertFalse(after.verified().isBefore(start.minusMillis(1)));
                assertFalse(after.verified().isAfter(after.updated()));
                var profile = read(student);
                assertEquals(userId,profile.get("userId").asLong());
                assertEquals(profileId,profile.get("id").asLong());
                assertEquals(after.verified(),Instant.parse(profile.get("verifiedAt").asString()));
                if (previous.verified() != null) {
                    assertTrue(after.verified().isAfter(previous.verified()));
                } else {
                    form.put("cgpa",9);
                    save(form);
                    assertUnverified();
                }
                previous = after;
            }
        }

        @Test @Tag("academicAudit")
        void rejectedEditsAndVerificationRequestsPreserveVerifiedRow() throws Exception {
            String admin = actor(Account.Role.ADMIN);
            String recruiter = actor(Account.Role.RECRUITER);
            var form = complete();
            save(form);
            verify(admin,true);
            var verified = row();
            String path = verification(profileId);
            var revoke = Map.of("academicVerified",false);
            for (String token : List.of(student,recruiter)) {
                error(api("PATCH",path,revoke,token),403,"FORBIDDEN");
                assertEquals(verified,row());
            }
            error(send(request("PATCH","/api/"+path,revoke)),401,"UNAUTHENTICATED");
            assertEquals(verified,row());
            error(api("PATCH",path,Map.of(),admin),400,"VALIDATION_FAILED");
            assertEquals(verified,row());
            error(api("PATCH",verification(Long.MAX_VALUE),revoke,admin),404,"NOT_FOUND");
            assertEquals(verified,row());
            form.put("graduationYear",year+9);
            form.put("cgpa",7);
            error(api("PUT",ME,form,student),400,"VALIDATION_FAILED");
            assertEquals(verified,row());
        }

        @Test @Tag("academicAudit")
        void everyAcademicChangeClearsVerificationAndBothAuditFields() throws Exception {
            String admin = actor(Account.Role.ADMIN);
            var form = complete();
            save(form);
            var replacements = Map.of("degree","BTech","departmentId",department("IT"),"graduationYear",year+2,
                    "cgpa",9,"tenthPercentage",81,"twelfthPercentage",83,"activeBacklogs",1);
            for (var change : replacements.entrySet()) {
                verify(admin,true);
                form.put(change.getKey(),change.getValue());
                var before = audit();
                var start = nextWrite(before);
                assertFalse(save(form).get("academicVerified").asBoolean(),change.getKey());
                assertUnverified();
                assertUpdated(before,start);
            }
        }

        @Test @Tag("academicAudit")
        void phoneSkillsAndEquivalentDecimalsPreserveOriginalVerification() throws Exception {
            var form = complete();
            save(form);
            verify(actor(Account.Role.ADMIN),true);
            var original = row();
            form.put("phone","+919876543211");
            var before = audit();
            var start = nextWrite(before);
            assertTrue(save(form).get("academicVerified").asBoolean());
            var phone = assertUpdated(before,start);
            assertEquals(before.verifier(),phone.verifier());
            assertEquals(before.verified(),phone.verified());
            form.put("skills","Java,SQL");
            form.put("cgpa",new java.math.BigDecimal("8.50"));
            start = nextWrite(phone);
            assertTrue(save(form).get("academicVerified").asBoolean());
            assertUpdated(phone,start);
            var stored = row();
            assertEquals(original.get("verified_at"), stored.get("verified_at"));
            assertEquals(original.get("verified_by"), stored.get("verified_by"));
            assertEquals(form.get("phone"),stored.get("phone"));
            assertEquals(form.get("skills"),stored.get("skills"));
        }

        @Test @Tag("m2Errors") void profileAndVerificationEnforceAuthenticationAndRoles() throws Exception {
            String recruiter = actor(Account.Role.RECRUITER);
            String admin = actor(Account.Role.ADMIN);
            var original = row();
            for (String method : List.of("GET","PUT")) {
                var body = method.equals("GET") ? null : complete();
                error(send(request(method,"/api/"+ME,body)),401,"UNAUTHENTICATED");
                for (String token : List.of(recruiter,admin)) error(api(method,ME,body,token),403,"FORBIDDEN");
            }
            String path = verification(profileId);
            var flag = Map.of("academicVerified",true);
            error(send(request("PATCH","/api/"+path,flag)),401,"UNAUTHENTICATED");
            for (String token : List.of(student,recruiter)) error(api("PATCH",path,flag,token),403,"FORBIDDEN");
            assertEquals(original,row());
        }

        @Test void verificationRequiresValidProfileIdAndExplicitFlag() throws Exception {
            String admin = actor(Account.Role.ADMIN);
            var flag = Map.of("academicVerified",true);
            error(api("PATCH","admin/students/invalid/verification",flag,admin),400,"VALIDATION_FAILED");
            error(api("PATCH",verification(Long.MAX_VALUE),flag,admin),404,"NOT_FOUND");
            error(api("PATCH",verification(profileId),Map.of(),admin),400,"VALIDATION_FAILED");
            assertUnverified();
        }

        @Test @Tag("m2Errors") void missingProfileReturnsNotFoundForBothStudentOperations() throws Exception {
            // Create an isolated account without a profile, leaving every registered student's row intact.
            String orphan = UUID.randomUUID()+"@example.test";
            jdbc.update("""
                    INSERT INTO users(full_name,email,password_hash,role,created_at,updated_at)
                    SELECT full_name,?,password_hash,role,created_at,updated_at FROM users WHERE id=?
                    """,orphan,userId);
            String token = "Bearer "+field(post("login",Map.of("email",orphan,"password",PW)),"accessToken");
            error(api("GET",ME,null,token),404,"NOT_FOUND");
            error(api("PUT",ME,complete(),token),404,"NOT_FOUND");
        }

        @Test @Tag("academicAudit") @Tag("m2Errors")
        void t11RetainedInactiveDepartmentCanBeLeftButCannotBeReselected() throws Exception {
            String admin = actor(Account.Role.ADMIN);
            var created = expect(api("POST","admin/departments",Map.of("code","T11PROFILE","name","Profile test"),admin),201);
            long id = created.get("id").asLong();
            var form = complete();
            form.put("departmentId",id);
            save(form);
            verify(admin,true);
            String path = "admin/departments/"+id+"/active";
            var before = audit();
            expect(api("PATCH",path,Map.of("active",false),admin),200);
            assertEquals(before,audit());
            form.put("skills","SQL");
            var start = nextWrite(before);
            assertTrue(save(form).get("academicVerified").asBoolean());
            var retained = assertUpdated(before,start);
            assertEquals(before.verifier(),retained.verifier());
            assertEquals(before.verified(),retained.verified());
            assertEquals(id,row().get("department_id"));
            save(complete());
            assertUnverified();
            verify(admin,true);
            var verified = row();
            error(api("PUT",ME,form,student),400,"VALIDATION_FAILED");
            assertEquals(verified,row());
            assertEquals(department("CSE"),row().get("department_id"));
            expect(api("PATCH",path,Map.of("active",true),admin),200);
            save(form);
            assertEquals(id,row().get("department_id"));
            assertUnverified();
        }

        @Nested
        @Tag("profileConcurrency")
        class ProfileConcurrencyTest {
            @Autowired ApplicationContext context;
            Advised repository;
            @Autowired EntityManager entityManager;
            static final int ROUNDS = 50;
            static final String LOCK_SQL = "SELECT id FROM student_profiles WHERE id=?";
            MethodInterceptor observer;
            String admin;
            long adminId;

            @BeforeEach void prepare() throws Exception {
                repository = context.getBean("profiles", Advised.class);
                admin = actor(Account.Role.ADMIN);
                adminId = expect(api("GET","auth/me",null,admin),200).get("id").asLong();
                save(complete());
            }

            // Observe the real repository inside the service transaction. Never replace its SQL.
            void observeLocks(MethodInterceptor callback) {
                observer = invocation -> {
                    String name = invocation.getMethod().getName();
                    if (!name.equals("lockOwn") && !name.equals("lockProfile")) return invocation.proceed();
                    assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                    return callback.invoke(invocation);
                };
                repository.addAdvice(0,observer);
            }

            @AfterEach void detach() {
                if (observer != null) repository.removeAdvice(observer);
            }

            HttpRequest edit(String token, Map<String,?> form) throws Exception {
                return request("PUT","/api/"+ME,form,"Authorization",token);
            }

            HttpRequest review(String token, boolean value) throws Exception {
                return request("PATCH","/api/"+verification(profileId),Map.of("academicVerified",value),
                        "Authorization",token);
            }

            CompletableFuture<HttpResponse<String>> submit(HttpRequest request) {
                return client.sendAsync(request,HttpResponse.BodyHandlers.ofString()).orTimeout(15,TimeUnit.SECONDS);
            }

            void assertExclusiveLock() throws SQLException {
                try (var connection = jdbc.getDataSource().getConnection();
                     var statement = connection.prepareStatement(LOCK_SQL+" FOR SHARE NOWAIT")) {
                    connection.setAutoCommit(false);
                    statement.setLong(1,profileId);
                    try {
                        var conflict = assertThrows(SQLException.class,statement::executeQuery);
                        assertEquals(3572,conflict.getErrorCode(),"MySQL ER_LOCK_NOWAIT");
                    } finally {
                        connection.rollback();
                    }
                }
            }

            // Hold the first request immediately after SELECT FOR UPDATE, before it mutates the entity.
            JsonNode overlap(HttpRequest first, HttpRequest second, boolean sameRow) throws Exception {
                var acquired = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                var competing = new CountDownLatch(1);
                var calls = new AtomicInteger();
                var predecessor = new AtomicReference<Map<String,Object>>();
                observeLocks(invocation -> {
                    if (calls.incrementAndGet() == 1) {
                        var locked = invocation.proceed();
                        acquired.countDown();
                        assertTrue(release.await(10,TimeUnit.SECONDS),"First request was not released");
                        return locked;
                    }
                    competing.countDown();
                    var locked = invocation.proceed();
                    if (sameRow) predecessor.set(row());
                    return locked;
                });
                try {
                    var initial = submit(first);
                    CompletableFuture<HttpResponse<String>> other;
                    try {
                        assertTrue(acquired.await(5,TimeUnit.SECONDS),"First request did not acquire its row");
                        assertExclusiveLock();
                        other = submit(second);
                        assertTrue(competing.await(5,TimeUnit.SECONDS),"Second request did not enter repository");
                        if (!sameRow) {
                            expect(other.get(5,TimeUnit.SECONDS),200);
                            assertFalse(initial.isDone());
                        }
                    } finally {
                        release.countDown();
                    }
                    var committed = expect(initial.get(),200);
                    var result = expect(other.get(),200);
                    assertEquals(2,calls.get());
                    if (sameRow) {
                        // The second writer must see the first committed version before its own changes.
                        var prior = predecessor.get();
                        assertEquals(committed.get("degree").asString(),prior.get("degree"));
                        assertEquals(committed.get("cgpa").asDouble(),((Number)prior.get("cgpa")).doubleValue());
                        assertEquals(committed.get("activeBacklogs").asInt(),((Number)prior.get("active_backlogs")).intValue());
                        assertEquals(committed.get("academicVerified").asBoolean(),prior.get("verified_by") != null);
                        assertEquals(committed.get("academicVerified").asBoolean(),prior.get("verified_at") != null);
                    }
                    return result;
                } finally {
                    detach();
                    observer = null;
                }
            }

            void assertVerification(boolean verified) throws Exception {
                var stored = audit();
                assertEquals(verified,read(student).get("academicVerified").asBoolean());
                assertEquals(verified,jdbc.queryForObject(
                        "SELECT academic_verified FROM student_profiles WHERE id=?",Boolean.class,profileId));
                if (verified) {
                    assertEquals(adminId,stored.verifier());
                    assertNotNull(stored.verified());
                    assertFalse(stored.verified().isAfter(stored.updated()));
                } else {
                    assertNull(stored.verifier());
                    assertNull(stored.verified());
                }
            }

            @Test void twoFullUpdatesCommitInLockOrderWithoutMixedFields() throws Exception {
                var first = complete();
                first.putAll(Map.of("degree","BE","cgpa",7,"skills","Java","activeBacklogs",1));
                var last = complete();
                last.putAll(Map.of("degree","BTech","cgpa",9,"skills","SQL","activeBacklogs",2));
                for (int round=0; round<ROUNDS; round++) {
                    verify(admin,true);
                    overlap(edit(student,first),edit(student,last),true);
                    var saved = row();
                    assertEquals("BTech",saved.get("degree"));
                    assertEquals("SQL",saved.get("skills"));
                    assertEquals(9,((Number)saved.get("cgpa")).intValue());
                    assertEquals(2,((Number)saved.get("active_backlogs")).intValue());
                    assertVerification(false);
                }
            }

            @Test void academicEditAndVerificationRespectBothLockOrders() throws Exception {
                var form = complete();
                for (int round=0; round<ROUNDS; round++) {
                    form.put("cgpa",9);
                    var verified = overlap(edit(student,form),review(admin,true),true);
                    assertEquals(9,verified.get("cgpa").asInt());
                    assertVerification(true);
                    verify(admin,false);
                    form.put("cgpa",7);
                    overlap(review(admin,true),edit(student,form),true);
                    assertEquals(7,((Number)row().get("cgpa")).intValue());
                    assertVerification(false);
                }
            }

            @Test void verificationAndRevocationCommitCoherentAuditFields() throws Exception {
                String revoker = actor(Account.Role.ADMIN);
                for (int round=0; round<ROUNDS; round++) {
                    overlap(review(admin,true),review(revoker,false),true);
                    assertVerification(false);
                    overlap(review(revoker,false),review(admin,true),true);
                    assertVerification(true);
                }
            }

            @Test void differentProfileCanCommitWhileFirstProfileRemainsLocked() throws Exception {
                String other = actor(Account.Role.STUDENT);
                var first = complete();
                var second = complete();
                first.put("skills","Java");
                second.put("skills","SQL");
                overlap(edit(student,first),edit(other,second),false);
                assertEquals("Java",row().get("skills"));
                assertEquals("SQL",read(other).get("skills").asString());
            }

            @Test @Tag("m2Errors") void exceptionAfterFlushRollsBackAcademicAndAuditChanges() throws Exception {
                verify(admin,true);
                var original = row();
                var flushed = new AtomicReference<Map<String,Object>>();
                observeLocks(invocation -> {
                    var result = invocation.proceed();
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void beforeCommit(boolean readOnly) {
                            entityManager.flush();
                            flushed.set(row());
                            throw new IllegalStateException("Test rollback after profile flush");
                        }
                    });
                    return result;
                });
                var form = complete();
                form.put("degree","BTech");
                var error = error(send(edit(student,form)),500,"INTERNAL_ERROR");
                assertEquals("Request failed",error.get("message").asString());
                assertEquals("BTech",flushed.get().get("degree"));
                assertNull(flushed.get().get("verified_by"));
                assertNull(flushed.get().get("verified_at"));
                assertEquals(original,row());
            }

            @Test void updateRetriesOnceInFreshTransactionAfterRealTimeout() throws Exception {
                verify(admin,true);
                var form = complete();
                form.put("cgpa",7);
                timeout(edit(student,form),true);
                assertEquals(7,((Number)row().get("cgpa")).intValue());
                assertVerification(false);
            }

            @Test @Tag("m2Errors") void verificationExhaustsOneRetryAndReturnsConflict() throws Exception {
                verify(admin,true);
                var original = row();
                timeout(review(admin,false),false);
                assertEquals(original,row());
            }

            @Test @Tag("deadlock")
            void deadlockVictimRetriesUpdateInFreshTransaction() throws Exception {
                verify(admin,true);
                var form = complete();
                form.put("cgpa",7);
                var result = deadlock(edit(student,form),1);
                expect(result,200);
                assertEquals(7,((Number)row().get("cgpa")).intValue());
                assertVerification(false);
            }

            @Test @Tag("deadlock")
            void secondDeadlockReturnsConflictWithoutRevokingVerification() throws Exception {
                verify(admin,true);
                var original = row();
                var result = deadlock(review(admin,false),2);
                error(result,409,"CONCURRENT_MODIFICATION");
                assertEquals(original,row());
            }

            // The request holds a marker, then asks for the profile through the actual JPA query.
            // The other transaction takes the same two locks in reverse order.
            record Cycle(CountDownLatch markerLocked, CountDownLatch profileLocked, CountDownLatch finished) {
                Cycle() { this(new CountDownLatch(1),new CountDownLatch(1),new CountDownLatch(1)); }
            }

            HttpResponse<String> deadlock(HttpRequest request, int failures) throws Exception {
                String marker = "DL"+profileId;
                jdbc.update("INSERT INTO departments(code,name) VALUES (?, 'Original')",marker);
                var cycles = List.of(new Cycle(),new Cycle());
                var attempts = new AtomicInteger();
                var outcomes = new CopyOnWriteArrayList<Integer>();
                var errors = new CopyOnWriteArrayList<String>();
                var sessions = new CopyOnWriteArrayList<Object>();
                observeLocks(invocation -> {
                    int attempt = attempts.getAndIncrement();
                    sessions.add(entityManager.getDelegate());
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) {
                            outcomes.add(status);
                        }
                    });
                    if (attempt >= failures) return invocation.proceed();
                    var cycle = cycles.get(attempt);
                    assertEquals(1,jdbc.update("UPDATE departments SET name='Uncommitted' WHERE code=?",marker));
                    cycle.markerLocked().countDown();
                    assertTrue(cycle.profileLocked().await(5,TimeUnit.SECONDS));
                    try {
                        return invocation.proceed();
                    } catch (RuntimeException failure) {
                        for (Throwable cause=failure; cause!=null; cause=cause.getCause()) {
                            if (cause instanceof SQLException sql) {
                                errors.add(sql.getErrorCode()+"/"+sql.getSQLState());
                                break;
                            }
                        }
                        assertInstanceOf(PessimisticLockingFailureException.class,failure);
                        throw failure;
                    } finally {
                        assertTrue(cycle.finished().await(5,TimeUnit.SECONDS));
                    }
                });

                var response = submit(request);
                for (int i=0; i<failures; i++) {
                    var cycle = cycles.get(i);
                    if (!cycle.markerLocked().await(5,TimeUnit.SECONDS)) break;
                    conflict(cycle,marker);
                }
                var result = response.get();
                assertEquals(Collections.nCopies(failures,"1213/40001"),errors);
                assertEquals(2,attempts.get(),"Initial request and exactly one retry");
                assertNotSame(sessions.get(0),sessions.get(1),"Retry must use a new persistence context");
                int rollback = TransactionSynchronization.STATUS_ROLLED_BACK;
                assertEquals(List.of(rollback,failures == 1 ? TransactionSynchronization.STATUS_COMMITTED : rollback),outcomes);
                assertEquals("Original",jdbc.queryForObject("SELECT name FROM departments WHERE code=?",String.class,marker));
                return result;
            }

            void conflict(Cycle cycle, String marker) throws SQLException {
                try (var blocker = jdbc.getDataSource().getConnection();
                     var weight = blocker.prepareStatement("INSERT INTO departments(code,name) VALUES (?, 'Temporary')");
                     var profile = blocker.prepareStatement(LOCK_SQL+" FOR UPDATE");
                     var probe = blocker.prepareStatement("SELECT name FROM departments WHERE code=? FOR UPDATE")) {
                    blocker.setAutoCommit(false);
                    try {
                        // Give InnoDB a larger rollback cost on this side so the request is the victim.
                        for (int i=0; i<12; i++) {
                            weight.setString(1,marker+"-"+i);
                            weight.addBatch();
                        }
                        weight.executeBatch();
                        profile.setLong(1,profileId);
                        try (var rows = profile.executeQuery()) { assertTrue(rows.next()); }
                        cycle.profileLocked().countDown();
                        probe.setQueryTimeout(6);
                        probe.setString(1,marker);
                        try (var rows = probe.executeQuery()) {
                            assertTrue(rows.next());
                            assertEquals("Original",rows.getString(1),"MySQL must undo the victim's marker write");
                        }
                    } finally {
                        blocker.rollback();
                    }
                } finally {
                    cycle.finished().countDown();
                }
            }

            void timeout(HttpRequest request, boolean releaseAfterFirst) throws Exception {
                var outcomes = new CopyOnWriteArrayList<Integer>();
                var timeouts = new AtomicInteger();
                var rolledBack = new CountDownLatch(1);
                observeLocks(invocation -> {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) {
                            outcomes.add(status);
                            if (status == STATUS_ROLLED_BACK) rolledBack.countDown();
                        }
                    });
                    int previous = jdbc.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout",Integer.class);
                    jdbc.execute("SET SESSION innodb_lock_wait_timeout=1");
                    try {
                        return invocation.proceed();
                    } catch (RuntimeException failure) {
                        for (Throwable cause=failure; cause!=null; cause=cause.getCause()) {
                            if (cause instanceof SQLException sql && sql.getErrorCode()==1205) {
                                timeouts.incrementAndGet();
                                break;
                            }
                        }
                        throw failure;
                    } finally {
                        jdbc.execute("SET SESSION innodb_lock_wait_timeout="+previous);
                    }
                });
                try (var blocker = jdbc.getDataSource().getConnection();
                     var lock = blocker.prepareStatement(LOCK_SQL+" FOR UPDATE")) {
                    blocker.setAutoCommit(false);
                    try {
                        lock.setLong(1,profileId);
                        try (var rows = lock.executeQuery()) { assertTrue(rows.next()); }
                        var response = submit(request);
                        assertTrue(rolledBack.await(6,TimeUnit.SECONDS),"Expected a rolled-back first attempt");
                        if (releaseAfterFirst) blocker.rollback();
                        var result = response.get();
                        assertEquals(releaseAfterFirst ? 1 : 2,timeouts.get(),"MySQL lock wait timeouts");
                        int rollback = TransactionSynchronization.STATUS_ROLLED_BACK;
                        assertEquals(List.of(rollback,releaseAfterFirst ? TransactionSynchronization.STATUS_COMMITTED : rollback),outcomes);
                        if (releaseAfterFirst) expect(result,200);
                        else error(result,409,"CONCURRENT_MODIFICATION");
                    } finally {
                        blocker.rollback();
                    }
                }
            }
        }
    }

    @Test void departmentsProfileAndVerification() throws Exception {
        String admin=actor(Account.Role.ADMIN), student=actor(Account.Role.STUDENT);
        var created=api("POST","admin/departments",Map.of("code","QA","name","Quality"),admin);
        assertEquals(201,created.statusCode());
        long dept=json.readTree(created.body()).get("id").asLong();
        assertEquals(400,api("PUT","students/me",Map.of("phone","bad"),student).statusCode());
        var profile=new HashMap<String,Object>(Map.of("phone","9876543210","departmentId",dept,"degree","BE",
                "graduationYear",java.time.Year.now().getValue()+1,"cgpa",8,"tenthPercentage",80,"twelfthPercentage",85,"activeBacklogs",0));
        var saved=api("PUT","students/me",profile,student);
        assertEquals(200,saved.statusCode());
        assertTrue(json.readTree(saved.body()).get("complete").asBoolean());
        long id=json.readTree(saved.body()).get("id").asLong();
        assertEquals(200,api("PATCH","admin/students/"+id+"/verification",Map.of("academicVerified",true),admin).statusCode());
        assertEquals(200,api("PATCH","admin/departments/"+dept+"/active",Map.of("active",false),admin).statusCode());
        profile.put("skills","Java");
        var same=api("PUT","students/me",profile,student);
        assertTrue(json.readTree(same.body()).get("academicVerified").asBoolean());
        profile.put("cgpa",9);
        assertFalse(json.readTree(api("PUT","students/me",profile,student).body()).get("academicVerified").asBoolean());
        assertFalse(send(request("GET","/api/departments",null)).body().contains("Quality"));
        assertEquals(400,api("PUT","students/me",profile,actor(Account.Role.STUDENT)).statusCode());
    }
    Map<String,Object> companyForm() {
        return new HashMap<>(Map.of("companyName",UUID.randomUUID().toString(),"companyEmail","hr@example.test",
                "contactPhone","9876543210","industry","Engineering"));
    }
    @Test void companyReviewAndResubmission() throws Exception {
        String admin=actor(Account.Role.ADMIN), recruiter=actor(Account.Role.RECRUITER);
        var form=companyForm();
        var created=api("POST","recruiters/companies",form,recruiter);
        assertEquals(201,created.statusCode());
        String path="admin/companies/"+json.readTree(created.body()).get("id").asLong()+"/approval";
        assertEquals(400,api("PATCH",path,Map.of("status","REJECTED"),admin).statusCode());
        assertEquals("REJECTED",field(api("PATCH",path,Map.of("status","REJECTED","reason","Incomplete"),admin),"approvalStatus"));
        assertEquals("PENDING",field(api("PUT","recruiters/companies/me",form,recruiter),"approvalStatus"));
        assertEquals("APPROVED",field(api("PATCH",path,Map.of("status","APPROVED"),admin),"approvalStatus"));
        form.put("industry","Software");
        assertEquals("APPROVED",field(api("PUT","recruiters/companies/me",form,recruiter),"approvalStatus"));
        form.put("website","https://example.test");
        assertEquals("PENDING",field(api("PUT","recruiters/companies/me",form,recruiter),"approvalStatus"));
        assertEquals(404,api("GET","recruiters/companies/me",null,actor(Account.Role.RECRUITER)).statusCode());
    }
    @Test void drivesValidateDatesRolesAndTransitions() throws Exception {
        String admin=actor(Account.Role.ADMIN), student=actor(Account.Role.STUDENT);
        var fields=new HashMap<String,Object>(Map.of("name","Career day","startDate","2026-01-02","endDate","2026-01-01"));
        assertEquals(403,api("POST","admin/drives",fields,student).statusCode());
        assertEquals(400,api("POST","admin/drives",fields,admin).statusCode());
        fields.put("endDate","2026-01-03");
        var created=api("POST","admin/drives",fields,admin);
        assertEquals(201,created.statusCode());
        String path="admin/drives/"+json.readTree(created.body()).get("id").asLong()+"/status";
        assertEquals(409,api("PATCH",path,Map.of("status","CLOSED"),admin).statusCode());
        assertEquals("ACTIVE",field(api("PATCH",path,Map.of("status","ACTIVE"),admin),"status"));
        assertTrue(api("GET","drives",null,student).body().contains("Career day"));
        assertEquals("CLOSED",field(api("PATCH",path,Map.of("status","CLOSED"),admin),"status"));
        assertFalse(api("GET","drives",null,student).body().contains("Career day"));
    }
    @Test void jobPublicationOwnershipSalaryAndFinalStates() throws Exception {
        String admin=actor(Account.Role.ADMIN), recruiter=actor(Account.Role.RECRUITER), student=actor(Account.Role.STUDENT);
        var company=api("POST","recruiters/companies",companyForm(),recruiter);
        String review="admin/companies/"+field(company,"id")+"/approval";
        var form=new HashMap<String,Object>(Map.of("title","Developer","jobRole","Engineer","description","Java services",
                "employmentType","FULL_TIME","location","Coimbatore","applicationDeadline",java.time.Instant.now().plusSeconds(86400).toString()));
        form.put("salaryMin",100);
        assertEquals(400,api("POST","recruiters/jobs",form,recruiter).statusCode());
        form.put("salaryPeriod","MONTHLY");
        var draft=api("POST","recruiters/jobs",form,recruiter);
        assertEquals(201,draft.statusCode(),draft.body());
        String id=field(draft,"id"), path="recruiters/jobs/"+id;
        assertEquals(404,api("GET","students/jobs/"+id,null,student).statusCode());
        assertEquals("COMPANY_NOT_APPROVED",field(api("PATCH",path+"/status",Map.of("status","PUBLISHED"),recruiter),"code"));
        assertEquals(200,api("PATCH",review,Map.of("status","APPROVED"),admin).statusCode());
        assertEquals("PUBLISHED",field(api("PATCH",path+"/status",Map.of("status","PUBLISHED"),recruiter),"status"));
        assertEquals(200,api("GET","students/jobs/"+id,null,student).statusCode());
        assertTrue(api("GET","students/jobs?q=Developer",null,student).body().contains("Java services"));
        assertFalse(api("GET","students/jobs?employmentType=CONTRACT",null,student).body().contains("Java services"));
        var preview=json.readTree(api("GET","students/jobs/"+id+"/eligibility",null,student).body());
        assertFalse(preview.get("eligible").asBoolean());
        assertEquals("PROFILE_INCOMPLETE",preview.get("reasons").get(0).get("code").asString());
        assertFalse(api("GET","students/jobs?eligibleOnly=true",null,student).body().contains("Java services"));
        assertEquals(200,api("PUT","students/me",Map.of("phone","9876543210","departmentId",1,"degree","BE",
                "graduationYear",java.time.Year.now().getValue()+1,"cgpa",8,"tenthPercentage",80,"twelfthPercentage",85,"activeBacklogs",0),student).statusCode());
        assertTrue(json.readTree(api("GET","students/jobs/"+id+"/eligibility",null,student).body()).get("eligible").asBoolean());
        assertTrue(api("GET","students/jobs?eligibleOnly=true",null,student).body().contains("Java services"));
        form.put("jobRole","Designer");
        assertEquals(409,api("PUT",path,form,recruiter).statusCode());
        long profileId=json.readTree(api("GET","students/me",null,student).body()).get("id").asLong();
        jdbc.update("INSERT INTO resumes(student_id,original_file_name,storage_key,content_type,size_bytes,uploaded_at) VALUES(?,'fixture.pdf',?,'application/pdf',32,NOW(3))",profileId,UUID.randomUUID().toString());
        long resume=jdbc.queryForObject("SELECT id FROM resumes WHERE student_id=?",Long.class,profileId);
        jdbc.update("INSERT INTO applications(student_id,job_id,resume_id,status,applied_at,updated_at) VALUES(?,?,?,'INTERVIEW_SCHEDULED',NOW(3),NOW(3))",profileId,id,resume);
        long application=jdbc.queryForObject("SELECT id FROM applications WHERE job_id=?",Long.class,id);
        jdbc.update("""
                INSERT INTO interviews(application_id,round_number,round_name,scheduled_at,mode,venue,status,created_by,created_at,updated_at)
                SELECT ?,1,'Technical',NOW(3),'OFFLINE','Campus','SCHEDULED',recruiter_user_id,NOW(3),NOW(3) FROM companies WHERE id=?
                """,application,field(company,"id"));
        form.put("jobRole","Engineer"); form.put("minCgpa",7);
        assertEquals(409,api("PUT",path,form,recruiter).statusCode());
        assertEquals("CANCELLED",field(api("PATCH",path+"/status",Map.of("status","CANCELLED"),recruiter),"status"));
        assertEquals(409,api("PATCH",path+"/status",Map.of("status","PUBLISHED"),recruiter).statusCode());
        assertEquals("REJECTED",jdbc.queryForObject("SELECT status FROM applications WHERE id=?",String.class,application));
        assertEquals("CANCELLED",jdbc.queryForObject("SELECT status FROM interviews WHERE application_id=?",String.class,application));
        assertEquals("JOB_CANCELLED",jdbc.queryForObject("SELECT note FROM application_status_history WHERE application_id=? AND changed_by IS NULL",String.class,application));
        String second=field(api("POST","recruiters/jobs",form,recruiter),"id");
        api("PATCH","recruiters/jobs/"+second+"/status",Map.of("status","PUBLISHED"),recruiter);
        jdbc.update("UPDATE job_postings SET application_deadline=UTC_TIMESTAMP()-INTERVAL 1 MINUTE WHERE id=?",second);
        expiry.closeExpired(); expiry.closeExpired();
        assertEquals("CLOSED",field(api("GET","recruiters/jobs/"+second,null,recruiter),"status"));
        assertEquals(404,api("GET",path,null,actor(Account.Role.RECRUITER)).statusCode());
    }
    @Test void driveBoundsAndCloseCascade() throws Exception {
        String admin=actor(Account.Role.ADMIN), recruiter=actor(Account.Role.RECRUITER);
        String company=field(api("POST","recruiters/companies",companyForm(),recruiter),"id");
        api("PATCH","admin/companies/"+company+"/approval",Map.of("status","APPROVED"),admin);
        var last=java.time.LocalDate.now().plusDays(7);
        var drive=api("POST","admin/drives",Map.of("name","Deadline boundary","startDate",last.toString(),"endDate",last.toString()),admin);
        String driveId=field(drive,"id"), status="admin/drives/"+driveId+"/status";
        var midnight=last.plusDays(1).atStartOfDay(java.time.ZoneId.of("Asia/Kolkata")).toInstant();
        var form=new HashMap<String,Object>(Map.of("title","Deadline test","jobRole","Engineer","description","Test",
                "employmentType","CONTRACT","location","Campus","driveId",Long.parseLong(driveId),"applicationDeadline",midnight.toString()));
        assertEquals("DRIVE_NOT_ACTIVE",field(api("POST","recruiters/jobs",form,recruiter),"code"));
        api("PATCH",status,Map.of("status","ACTIVE"),admin);
        assertEquals("DEADLINE_OUTSIDE_DRIVE",field(api("POST","recruiters/jobs",form,recruiter),"code"));
        form.put("applicationDeadline",midnight.minusMillis(1).toString());
        String first="recruiters/jobs/"+field(api("POST","recruiters/jobs",form,recruiter),"id");
        String draft="recruiters/jobs/"+field(api("POST","recruiters/jobs",form,recruiter),"id");
        assertEquals("PUBLISHED",field(api("PATCH",first+"/status",Map.of("status","PUBLISHED"),recruiter),"status"));
        api("PATCH",status,Map.of("status","CLOSED"),admin);
        assertEquals("CLOSED",field(api("GET",first,null,recruiter),"status"));
        assertEquals("DRAFT",field(api("GET",draft,null,recruiter),"status"));
        assertEquals("DRIVE_NOT_ACTIVE",field(api("PATCH",draft+"/status",Map.of("status","PUBLISHED"),recruiter),"code"));
    }

    @Test void registrationLoginAndAuthorization() throws Exception {
        String email=UUID.randomUUID()+"@example.test";
        var data=registration("  "+email.toUpperCase(Locale.ROOT)+"  ");
        var result=post("register/student",data);
        assertEquals(201,result.statusCode()); assertEquals(email,field(result,"email"));
        assertEquals("EMAIL_TAKEN",field(post("register/student",data),"code"));
        var forged=new HashMap<>(data); forged.put("role","ADMIN");
        assertEquals(400,post("register/student",forged).statusCode());
        var bad=new HashMap<>(data); bad.put("password","short");
        assertEquals(400,post("register/student",bad).statusCode());
        assertEquals(201,post("register/recruiter",Map.of("email","r"+email,"fullName","Recruiter","password",PW)).statusCode());
        var login=post("login",Map.of("email",email,"password",PW));
        assertEquals(200,login.statusCode());
        String bearer="Bearer "+field(login,"accessToken");
        assertEquals(200,send(request("GET","/api/auth/me",null,"Authorization",bearer)).statusCode());
        assertEquals(403,send(request("GET","/api/admin/departments",null,"Authorization",bearer)).statusCode());
        jdbc.update("UPDATE users SET active=false WHERE email=?",email);
        assertEquals(401,send(request("GET","/api/auth/me",null,"Authorization",bearer)).statusCode());
        var disabled=post("login",Map.of("email",email,"password",PW));
        var unknown=post("login",Map.of("email","missing"+email,"password",PW));
        assertEquals(401,disabled.statusCode()); assertEquals(field(unknown,"message"),field(disabled,"message"));
    }
    @Test void rotateRaceGraceReuseAndCookieOnlyLogout() throws Exception {
        String email=UUID.randomUUID()+"@example.test";
        post("register/student",registration(email));
        var login=post("login",Map.of("email",email,"password",PW));
        String old=cookie(login);
        assertTrue(login.headers().firstValue("Set-Cookie").orElseThrow().contains("HttpOnly"));
        assertEquals(403,post("refresh",Map.of(),"Cookie",old).statusCode());
        assertEquals(403,post("logout",Map.of(),"Cookie",old,"Origin","https://foreign.example").statusCode());
        var req=request("POST","/api/auth/refresh",Map.of(),"Cookie",old,"Origin","http://localhost:5173");
        var first=client.sendAsync(req,HttpResponse.BodyHandlers.ofString());
        var second=client.sendAsync(req,HttpResponse.BodyHandlers.ofString());
        var results=List.of(first.get(),second.get());
        assertEquals(List.of(200,401),results.stream().map(HttpResponse::statusCode).sorted().toList());
        String latest=cookie(results.stream().filter(r->r.statusCode()==200).findFirst().orElseThrow());
        var valid=post("refresh",Map.of(),"Cookie",latest,"Origin","http://localhost:5173");
        assertEquals(200,valid.statusCode());
        jdbc.update("UPDATE refresh_tokens SET revoked_at=UTC_TIMESTAMP()-INTERVAL 20 SECOND WHERE token_hash=?",
                AuthService.hash(old.substring(old.indexOf('=')+1)));
        assertEquals(401,send(req).statusCode());
        assertEquals(401,post("refresh",Map.of(),"Cookie",cookie(valid),"Origin","http://localhost:5173").statusCode());
        var again=post("login",Map.of("email",email,"password",PW));
        assertEquals(204,post("logout",Map.of(),"Cookie",cookie(again),"Origin","http://localhost:5173","Authorization","Bearer expired").statusCode());
        assertEquals(401,post("refresh",Map.of(),"Cookie",cookie(again),"Origin","http://localhost:5173").statusCode());
    }
    @Test @Tag("m2Errors") void forcedChangeAndRevocation() throws Exception {
        var login=post("login",Map.of("email","bootstrap@example.test","password","TestOnly9Initial"));
        assertEquals(200,login.statusCode());
        String bearer="Bearer "+field(login,"accessToken");
        error(send(request("GET","/api/admin/departments",null,"Authorization",bearer)),403,"PASSWORD_CHANGE_REQUIRED");
        assertEquals(400,post("change-password",Map.of("currentPassword","TestOnly9Initial","newPassword","weak"),"Authorization",bearer).statusCode());
        assertEquals(204,post("change-password",Map.of("currentPassword","TestOnly9Initial","newPassword",PW),"Authorization",bearer).statusCode());
        assertEquals(401,post("refresh",Map.of(),"Cookie",cookie(login),"Origin","http://localhost:5173").statusCode());
        var again=post("login",Map.of("email","bootstrap@example.test","password",PW));
        assertFalse(json.readTree(again.body()).get("mustChangePassword").asBoolean());
    }
    @Nested @Tag("m2Docs")
    class ProfileDocumentationTest {
        JsonNode document;
        JsonNode schemas;

        @BeforeEach void specification() throws Exception {
            var response = send(request("GET","/v3/api-docs",null));
            assertEquals(200,response.statusCode());
            document = json.readTree(response.body());
            schemas = document.at("/components/schemas");
        }

        @Test void swaggerUiLoadsLocalConfigurationAndAssets() throws Exception {
            var html = send(request("GET","/swagger-ui/index.html",null));
            assertEquals(200,html.statusCode());
            assertTrue(html.body().contains("swagger-ui-bundle.js"));
            for (String file : List.of("swagger-ui-bundle.js","swagger-ui.css","swagger-initializer.js")) {
                var asset = send(request("GET","/swagger-ui/"+file,null));
                assertEquals(200,asset.statusCode(),file);
                assertFalse(asset.body().isBlank());
            }
            var config = send(request("GET","/v3/api-docs/swagger-config",null));
            assertEquals(200,config.statusCode());
            assertEquals("/v3/api-docs",field(config,"url"));
        }

        void operation(String path, String method, String role, String input, String output, String... errors) {
            var op = document.get("paths").get("/api/"+path).get(method);
            String tag = path.contains("departments") ? "Departments" : "Student profiles";
            assertEquals(tag,op.at("/tags/0").asString());
            assertFalse(op.get("summary").asString().isBlank());
            assertFalse(op.get("description").asString().isBlank());
            if (role == null) {
                assertTrue(op.path("security").isEmpty());
            } else {
                assertTrue(op.at("/security/0/bearerAuth").isArray());
                assertTrue(op.get("description").asString().contains(role));
            }
            if (input != null) {
                assertTrue(op.at("/requestBody/required").asBoolean());
                assertEquals("#/components/schemas/"+input, op.at("/requestBody/content/application~1json/schema/$ref").asString());
            }
            String success = method.equals("post") ? "201" : "200";
            var responses = op.get("responses");
            assertEquals("#/components/schemas/"+output,
                    responses.at("/"+success+"/content/application~1json/schema/$ref").asString());
            for (String status : errors) {
                assertEquals("#/components/schemas/ApiError",
                        responses.at("/"+status+"/content/application~1json/schema/$ref").asString(),path+" "+status);
            }
            if (responses.has("409")) {
                String code = method.equals("post") ? "CONFLICT" : "CONCURRENT_MODIFICATION";
                assertTrue(responses.at("/409/description").asString().contains(code));
            }
        }

        @Test void documentsAllEightOperationsAndRoleBoundaries() {
            assertEquals("bearer",document.at("/components/securitySchemes/bearerAuth/scheme").asString());
            operation("departments","get",null,null,"PagesDepartmentView","400","500");
            operation("admin/departments","get","ADMIN",null,"PagesDepartmentView","400","401","403","500");
            operation("admin/departments","post","ADMIN","NewDepartment","DepartmentView","400","401","403","409","415","500");
            operation("admin/departments/{id}","put","ADMIN","Rename","DepartmentView","400","401","403","404","409","415","500");
            operation("admin/departments/{id}/active","patch","ADMIN","Active","DepartmentView","400","401","403","404","409","415","500");
            operation("students/me","get","STUDENT",null,"StudentProfileView","401","403","404","500");
            operation("students/me","put","STUDENT","StudentProfileFields","StudentProfileView","400","401","403","404","409","415","500");
            operation("admin/students/{id}/verification","patch","ADMIN","Verify","StudentProfileView","400","401","403","404","409","415","500");
        }

        @Test void documentsConstraintsAndFlatProfileResponse() {
            assertEquals(Set.of("code","name"),new HashSet<>(schemas.at("/NewDepartment/required").values()
                    .stream().map(JsonNode::asString).toList()));
            assertEquals(20,schemas.at("/NewDepartment/properties/code/maxLength").asInt());
            assertEquals(100,schemas.at("/Rename/properties/name/maxLength").asInt());
            assertEquals("active",schemas.at("/Active/required/0").asString());
            assertEquals("academicVerified",schemas.at("/Verify/required/0").asString());
            assertEquals("#/components/schemas/DepartmentView",schemas.at("/PagesDepartmentView/properties/content/items/$ref").asString());
            var fields = schemas.at("/StudentProfileFields/properties");
            assertTrue(schemas.at("/StudentProfileFields/required").isEmpty());
            assertEquals(Set.of("integer","null"),new HashSet<>(fields.at("/activeBacklogs/type").values()
                    .stream().map(JsonNode::asString).toList()));
            assertEquals(32767,fields.at("/activeBacklogs/maximum").asInt());
            assertEquals(2000,fields.at("/skills/maxLength").asInt());
            assertEquals(10,fields.at("/cgpa/maximum").asInt());
            assertEquals(0.01,fields.at("/cgpa/multipleOf").asDouble());
            assertEquals(100,fields.at("/twelfthPercentage/maximum").asInt());
            var profile = schemas.at("/StudentProfileView/properties");
            assertTrue(profile.propertyNames().containsAll(fields.propertyNames()));
            assertTrue(profile.propertyNames().containsAll(List.of("id","userId","complete","academicVerified","verifiedBy","verifiedAt")));
            assertFalse(profile.has("fields"));
            assertEquals(Set.of("timestamp","status","error","code","message","path","requestId"),
                    new HashSet<>(schemas.at("/ApiError/required").values().stream().map(JsonNode::asString).toList()));
            assertEquals(Set.of("field","message"),schemas.at("/ApiError/properties/fieldErrors/items/properties").propertyNames());
        }
    }

    @Test void swaggerIncludesAuthenticationAndErrors() throws Exception {
        var response=send(request("GET","/v3/api-docs",null));
        assertEquals(200,response.statusCode());
        var document=json.readTree(response.body());
        assertTrue(document.get("paths").get("/api/auth/login").get("post").get("responses").has("429"));
        assertTrue(document.get("components").get("schemas").has("ApiError"));
    }
    @Test void throttlesFailures() throws Exception {
        var body=Map.of("email","rate@example.test","password",PW);
        for(int i=0;i<5;i++) assertEquals(401,post("login",body).statusCode());
        var limited=post("login",body);
        assertEquals(429,limited.statusCode()); assertTrue(limited.headers().firstValue("Retry-After").isPresent());
    }
}
