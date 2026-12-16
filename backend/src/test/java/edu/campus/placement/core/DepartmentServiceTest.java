package edu.campus.placement.core;

import edu.campus.placement.common.ApiFailure;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringJUnitConfig
class DepartmentServiceTest {
    @Configuration
    @EnableMethodSecurity
    @Import(DepartmentService.class)
    static class Config {}

    @MockitoBean Departments departments;
    @Autowired DepartmentService service;

    private void asRole(String role) {
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                "actor", null, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @AfterEach void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    private Department department() {
        var department = new Department("IT", "Information Technology");
        department.id = 7L;
        return department;
    }

    @Test void publicListingUsesActiveQueryAndStablePagination() {
        var request = PageRequest.of(1, 2, Sort.by("name", "id"));
        when(departments.findByActiveTrue(request)).thenReturn(new PageImpl<>(List.of(department()), request, 3));
        var page = service.active(1, 2, "name,asc");
        assertEquals(List.of(department().view()), page.content());
        assertEquals(1, page.page());
        assertEquals(3, page.totalElements());
        assertEquals(2, page.totalPages());
    }

    @Test void administratorCanSortAllDepartmentsByActivity() {
        asRole("ADMIN");
        var inactive = department();
        inactive.active = false;
        var request = PageRequest.of(0, 20, Sort.by("active", "id"));
        when(departments.findAll(request)).thenReturn(new PageImpl<>(List.of(inactive), request, 1));
        assertEquals(List.of(inactive.view()), service.all(0, 20, "active,asc").content());
        assertThrows(ApiFailure.class, () -> service.active(0, 20, "active,asc"));
    }

    @Test void createTrimsFieldsAndDefaultsToActive() {
        asRole("ADMIN");
        when(departments.save(any(Department.class))).thenAnswer(invocation -> {
            Department saved = invocation.getArgument(0);
            saved.id = 7L;
            return saved;
        });
        assertEquals(department().view(), service.create(" IT ", " Information Technology "));
    }

    @Test void renamePreservesIdentityAndInactiveStatus() {
        asRole("ADMIN");
        var existing = department();
        existing.active = false;
        when(departments.findById(7L)).thenReturn(Optional.of(existing));
        assertEquals(new Department.View(7, "IT", "Computing", false), service.rename(7, " Computing "));
        assertEquals("Computing", existing.name);
    }

    @Test void activationChangesSelectionWithoutDeletingTheDepartment() {
        asRole("ADMIN");
        when(departments.findById(7L)).thenReturn(Optional.of(department()));
        service.setActive(7, false);
        assertFalse(service.isActive(7));
        assertEquals(department().view(), service.setActive(7, true));
        assertTrue(service.isActive(7));
        verify(departments, never()).deleteById(anyLong());
    }

    @Test void missingDepartmentCannotBeSelectedOrModified() {
        asRole("ADMIN");
        assertFalse(service.isActive(99));
        var rename = assertThrows(ApiFailure.class, () -> service.rename(99, "Missing"));
        var toggle = assertThrows(ApiFailure.class, () -> service.setActive(99, false));
        for (var error : List.of(rename, toggle)) {
            assertEquals(HttpStatus.NOT_FOUND, error.status);
            assertEquals("NOT_FOUND", error.code);
        }
    }

    @Test void nonAdminsCannotCallManagementMethodsDirectly() {
        for (String role : List.of("STUDENT", "RECRUITER")) {
            asRole(role);
            assertThrows(AccessDeniedException.class, () -> service.all(0, 20, "name"));
            assertThrows(AccessDeniedException.class, () -> service.create("IT", "Information Technology"));
            assertThrows(AccessDeniedException.class, () -> service.rename(7, "Computing"));
            assertThrows(AccessDeniedException.class, () -> service.setActive(7, false));
        }
        verifyNoInteractions(departments);
    }
}
