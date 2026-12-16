package edu.campus.placement.core;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EligibilityTest {
    final EligibilityService service=new EligibilityService();
    final StudentProfile student=new StudentProfile();
    final Job job=new Job();
    EligibilityTest() {
        student.phone="9876543210"; student.departmentId=1L; student.degree="BE"; student.graduationYear=2028;
        student.cgpa=new BigDecimal("8.17"); student.tenthPercentage=new BigDecimal("87"); student.twelfthPercentage=new BigDecimal("92.5");
        student.activeBacklogs=0;
        job.minCgpa=new BigDecimal("7.50"); job.minTenthPercentage=new BigDecimal("75"); job.minTwelfthPercentage=new BigDecimal("75");
        job.graduationYear=2028; job.eligibleDepartmentIds.add(1L);
    }
    @Test void workedExampleAndInclusiveBoundaries() {
        assertTrue(service.evaluate(student,job).eligible());
        student.cgpa=new BigDecimal("7.5"); student.tenthPercentage=job.minTenthPercentage; student.twelfthPercentage=job.minTwelfthPercentage;
        job.maxActiveBacklogs=0;
        assertTrue(service.evaluate(student,job).eligible());
        student.cgpa=new BigDecimal("7.49");
        var result=service.evaluate(student,job);
        assertFalse(result.eligible());
        var reason=result.reasons().getFirst();
        assertEquals("CGPA_BELOW_MINIMUM",reason.code());
        assertEquals("7.50",reason.required()); assertEquals("7.49",reason.actual());
    }
    @Test void collectsEachFailedCriterionAndReportsMissingValuesOnce() {
        student.phone=null; student.cgpa=BigDecimal.ONE; student.departmentId=2L; student.graduationYear=2027;
        student.tenthPercentage=BigDecimal.ONE; student.twelfthPercentage=BigDecimal.ONE;
        student.activeBacklogs=2; job.maxActiveBacklogs=1;
        var reasons=service.evaluate(student,job).reasons();
        assertEquals(List.of("PROFILE_INCOMPLETE","CGPA_BELOW_MINIMUM","TENTH_BELOW_MINIMUM","TWELFTH_BELOW_MINIMUM",
                "BACKLOGS_ABOVE_LIMIT","GRADUATION_YEAR_MISMATCH","DEPARTMENT_NOT_ELIGIBLE"),reasons.stream().map(r->r.code()).toList());
        student.twelfthPercentage=null;
        reasons=service.evaluate(student,job).reasons();
        assertEquals(List.of("phone","twelfthPercentage"),reasons.getFirst().missingFields());
        assertFalse(reasons.stream().anyMatch(r->r.code().equals("TWELFTH_BELOW_MINIMUM")));
    }
    @Test void noRestrictionsStillRequiresCompleteProfile() {
        var unrestricted=new Job();
        assertTrue(service.evaluate(student,unrestricted).eligible());
        student.cgpa=null;
        assertFalse(service.evaluate(student,unrestricted).eligible());
    }
}
