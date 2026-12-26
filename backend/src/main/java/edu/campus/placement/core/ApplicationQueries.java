package edu.campus.placement.core;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import edu.campus.placement.auth.AuthService.User;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true)
class ApplicationQueries {
    record ApplicantStudentView(String fullName,String email,String phone,String departmentName,
                                String degree,Short graduationYear,BigDecimal cgpa,BigDecimal tenthPercentage,
                                BigDecimal twelfthPercentage,Short activeBacklogs,String skills,boolean academicVerified) {}
    record Applicant(@JsonUnwrapped Application.View application,ApplicantStudentView student) {}
    record StudentDetail(@JsonUnwrapped Application.View application,List<ApplicationHistory.Entry> history,
                         List<ApplicationHistory.Interview> interviews) {}
    record RecruiterDetail(@JsonUnwrapped Application.View application,ApplicantStudentView student,
                           List<ApplicationHistory.Entry> history,List<ApplicationHistory.Interview> interviews) {}

    private final Applications applications;
    private final ApplicationHistory history;
    private final Profiles profiles;
    private final Jobs jobs;
    private final Companies companies;
    private final NamedParameterJdbcTemplate jdbc;

    ApplicationQueries(Applications applications,ApplicationHistory history,Profiles profiles,Jobs jobs,
                       Companies companies,NamedParameterJdbcTemplate jdbc) {
        this.applications=applications;
        this.history=history;
        this.profiles=profiles;
        this.jobs=jobs;
        this.companies=companies;
        this.jdbc=jdbc;
    }

    private Pageable page(int page,int size,String sort) {
        return Pages.request(page,size,sort,"id","appliedAt","status");
    }

    @PreAuthorize("hasRole('STUDENT') and #user == principal")
    public Pages<Application.View> mine(User user,Application.Status status,int page,int size,String sort) {
        long student=profiles.findByUserId(user.id()).orElseThrow(ProfileController::missing).id;
        return Pages.of(applications.byStudent(student,status,page(page,size,sort)).map(Application::view));
    }

    @PreAuthorize("hasRole('STUDENT') and #user == principal")
    public StudentDetail studentDetail(User user,long id) {
        applications.studentVersion(id,user.id()).orElseThrow(ProfileController::missing);
        var app=applications.findById(id).orElseThrow(ProfileController::missing);
        return new StudentDetail(app.view(),history.entries(id),history.interviews(id));
    }

    @PreAuthorize("hasRole('RECRUITER') and #user == principal")
    public Pages<Applicant> applicants(User user,long job,Application.Status status,int page,int size,String sort) {
        long company=companies.findIdByOwner(user.id()).orElseThrow(ProfileController::missing);
        jobs.findByIdAndCompanyId(job,company).orElseThrow(ProfileController::missing);
        var results=applications.byJob(job,status,page(page,size,sort));
        var students=students(results.stream().map(a->a.studentId).toList());
        return Pages.of(results.map(a->new Applicant(a.view(),students.get(a.studentId))));
    }

    @PreAuthorize("hasRole('RECRUITER') and #user == principal")
    public RecruiterDetail recruiterDetail(User user,long id) {
        applications.recruiterVersion(id,user.id()).orElseThrow(ProfileController::missing);
        var app=applications.findById(id).orElseThrow(ProfileController::missing);
        var student=students(List.of(app.studentId)).get(app.studentId);
        return new RecruiterDetail(app.view(),student,history.entries(id),history.interviews(id));
    }

    // One allowlisted projection per page. Profile IDs are internal join keys only.
    private Map<Long,ApplicantStudentView> students(List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        var results=new HashMap<Long,ApplicantStudentView>();
        jdbc.query("""
                SELECT p.id,u.full_name,u.email,p.phone,d.name,p.degree,p.graduation_year,p.cgpa,
                       p.tenth_percentage,p.twelfth_percentage,p.active_backlogs,p.skills,p.academic_verified
                FROM student_profiles p JOIN users u ON u.id=p.user_id
                LEFT JOIN departments d ON d.id=p.department_id WHERE p.id IN (:ids)
                """,Map.of("ids",ids),rs->{
            results.put(rs.getLong("id"),new ApplicantStudentView(rs.getString("full_name"),rs.getString("email"),
                    rs.getString("phone"),rs.getString("name"),rs.getString("degree"),rs.getObject("graduation_year",Short.class),
                    rs.getBigDecimal("cgpa"),rs.getBigDecimal("tenth_percentage"),rs.getBigDecimal("twelfth_percentage"),
                    rs.getObject("active_backlogs",Short.class),rs.getString("skills"),rs.getBoolean("academic_verified")));
        });
        return results;
    }
}
