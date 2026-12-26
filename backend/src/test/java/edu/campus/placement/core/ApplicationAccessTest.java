package edu.campus.placement.core;

import edu.campus.placement.auth.AuthService.User;
import edu.campus.placement.common.ApiFailure;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Tag("m8")
@SpringJUnitConfig
class ApplicationAccessTest {
    @Configuration @EnableMethodSecurity
    @Import({ApplicationService.class,ApplicationQueries.class})
    static class Config {}

    @MockitoBean Jobs jobs;
    @MockitoBean Profiles profiles;
    @MockitoBean Companies companies;
    @MockitoBean Resumes resumes;
    @MockitoBean Applications applications;
    @MockitoBean EligibilityService eligibility;
    @MockitoBean ApplicationHistory history;
    @MockitoBean NotificationService notifications;
    @MockitoBean Clock clock;
    @MockitoBean NamedParameterJdbcTemplate jdbc;
    @Autowired ApplicationService service;
    @Autowired ApplicationQueries queries;

    User login(String role) {
        var user=new User(42,"","",role,false);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                user,null,List.of(new SimpleGrantedAuthority("ROLE_"+role))));
        return user;
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    @Test void noSubstitutedPrincipalOrWrongRole() {
        var student=login("STUDENT");
        var other=new User(43,"","","STUDENT",false);
        assertThrows(AccessDeniedException.class,()->service.apply(other,1,null));
        assertThrows(AccessDeniedException.class,()->queries.studentDetail(other,1));
        assertThrows(AccessDeniedException.class,()->service.change(student,1,Application.Status.REJECTED,null));
        var recruiter=login("RECRUITER");
        assertThrows(AccessDeniedException.class,()->service.withdraw(recruiter,1));
        assertThrows(AccessDeniedException.class,()->queries.mine(recruiter,null,0,20,"id"));
        verifyNoInteractions(jobs,applications,profiles,history);
    }

    @Test void ownershipIsCheckedBeforeLockOrReadingDetails() {
        var recruiter=login("RECRUITER");
        when(applications.recruiterVersion(1,42)).thenReturn(Optional.empty());
        assertEquals(404,assertThrows(ApiFailure.class,()->service.change(recruiter,1,Application.Status.REJECTED,null)).status.value());
        assertEquals(404,assertThrows(ApiFailure.class,()->queries.recruiterDetail(recruiter,1)).status.value());
        var student=login("STUDENT");
        assertEquals(404,assertThrows(ApiFailure.class,()->service.withdraw(student,1)).status.value());
        assertEquals(404,assertThrows(ApiFailure.class,()->queries.studentDetail(student,1)).status.value());
        verify(applications,never()).lock(anyLong());
        verify(applications,never()).findById(anyLong());
        verifyNoInteractions(history,notifications);
    }

    @Test void firstInterviewUsesSystemTransitionWithHistoryAndNotice() {
        var app=new Application();
        app.id=9L;
        app.studentId=55;
        app.status=Application.Status.SHORTLISTED;
        when(clock.instant()).thenReturn(java.time.Instant.EPOCH);
        when(applications.studentUser(55)).thenReturn(88L);
        service.firstInterviewScheduled(app);
        assertEquals(Application.Status.INTERVIEW_SCHEDULED,app.status);
        verify(history).append(app,Application.Status.SHORTLISTED,null,null,java.time.Instant.EPOCH);
        verify(notifications).statusChanged(app,88L);
    }
}
