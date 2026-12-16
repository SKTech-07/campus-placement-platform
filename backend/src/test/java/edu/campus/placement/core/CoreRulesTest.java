package edu.campus.placement.core;

import edu.campus.placement.common.ApiFailure;
import java.time.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoreRulesTest {
    @Test void materialChangeClearsReviewAndCosmeticChangesKeepApproval() {
        var company=new Company();
        company.edit(new Company.Form("Placement","hr@example.test","111","site","industry","about"));
        company.approvalStatus=Company.Status.APPROVED;
        company.reviewedBy=1L;
        company.reviewedAt=Instant.EPOCH;
        company.edit(new Company.Form("Placement","HR@example.test","222","site","services","new description"));
        assertEquals(Company.Status.APPROVED,company.approvalStatus);
        company.edit(new Company.Form("Placement","hr@example.test","222","new site","services","new description"));
        assertEquals(Company.Status.PENDING,company.approvalStatus);
        assertNull(company.reviewedBy); assertNull(company.reviewedAt);
    }

    @Test void driveEndUsesCollegeMidnightAndRejectsReversedDates() {
        var last=LocalDate.of(2028,1,1);
        assertEquals(Instant.parse("2028-01-01T18:30:00Z"),Drive.endExclusive(last));
        assertThrows(ApiFailure.class,()->new Drive().apply(new Drive.Form("Drive",null,last,last.minusDays(1))));
    }

    @Test void jobSalaryRangeAndPeriodMustAgree() {
        var now=Instant.parse("2028-01-01T00:00:00Z");
        var job=new Job();
        assertThrows(ApiFailure.class,()->job.edit(salaryForm("200","100",Job.Period.MONTHLY,now),false,now));
        assertThrows(ApiFailure.class,()->job.edit(salaryForm("200",null,null,now),false,now));
        assertThrows(ApiFailure.class,()->job.edit(salaryForm(null,null,Job.Period.YEARLY,now),false,now));
        job.edit(salaryForm("100","100",Job.Period.YEARLY,now),false,now);
        assertEquals(Job.Period.YEARLY,job.salaryPeriod);
    }

    private Job.Form salaryForm(String min,String max,Job.Period period,Instant deadline) {
        return new Job.Form("Developer","Engineer","Software",null,Job.Employment.FULL_TIME,"Campus",null,
                min==null?null:new java.math.BigDecimal(min),max==null?null:new java.math.BigDecimal(max),
                period,null,null,null,null,null,null,deadline);
    }

    @Test void changedAcademicFieldClearsVerificationButSkillsPreserveIt() {
        var profile=new StudentProfile();
        var base=new StudentProfile.Fields(null,null,"BE",null,null,null,null,null,"Java");
        profile.update(base); profile.verify(true,5L,Instant.EPOCH);
        profile.update(new StudentProfile.Fields(null,null,"BE",null,null,null,null,null,"SQL"));
        assertTrue(profile.academicVerified);
        profile.update(new StudentProfile.Fields(null,null,"BTech",null,null,null,null,null,"SQL"));
        assertFalse(profile.academicVerified); assertNull(profile.verifiedBy); assertNull(profile.verifiedAt);
    }
}
