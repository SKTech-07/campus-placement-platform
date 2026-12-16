package edu.campus.placement.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;

@Service
class EligibilityService {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Reason(String code,String message,String required,String actual,List<String> missingFields) {}
    record Result(boolean eligible,List<Reason> reasons) {}

    Result evaluate(StudentProfile student,Job job) {
        var reasons=new ArrayList<Reason>();
        var missing=student.missing();
        if (!missing.isEmpty()) reasons.add(new Reason("PROFILE_INCOMPLETE","Complete the missing profile fields",
                "Complete profile","Missing "+String.join(", ",missing),List.copyOf(missing)));
        minimum(reasons,"CGPA_BELOW_MINIMUM","CGPA",job.minCgpa,student.cgpa);
        minimum(reasons,"TENTH_BELOW_MINIMUM","10th percentage",job.minTenthPercentage,student.tenthPercentage);
        minimum(reasons,"TWELFTH_BELOW_MINIMUM","12th percentage",job.minTwelfthPercentage,student.twelfthPercentage);
        if (job.maxActiveBacklogs!=null && student.activeBacklogs!=null && student.activeBacklogs>job.maxActiveBacklogs)
            reasons.add(reason("BACKLOGS_ABOVE_LIMIT","Active backlogs exceed the limit",job.maxActiveBacklogs,student.activeBacklogs));
        if (job.graduationYear!=null && student.graduationYear!=null && !job.graduationYear.equals(student.graduationYear))
            reasons.add(reason("GRADUATION_YEAR_MISMATCH","Graduation year differs from the required year",job.graduationYear,student.graduationYear));
        if (!job.eligibleDepartmentIds.isEmpty() && student.departmentId!=null && !job.eligibleDepartmentIds.contains(student.departmentId))
            reasons.add(reason("DEPARTMENT_NOT_ELIGIBLE","Department is outside the eligible list",new TreeSet<>(job.eligibleDepartmentIds),student.departmentId));
        return new Result(reasons.isEmpty(),List.copyOf(reasons));
    }
    private static Reason reason(String code,String message,Object required,Object actual) {
        return new Reason(code,message,required.toString(),actual.toString(),null);
    }
    private static void minimum(List<Reason> reasons,String code,String label,BigDecimal required,BigDecimal actual) {
        if (required!=null && actual!=null && actual.compareTo(required)<0)
            reasons.add(reason(code,label+" "+actual+" is below the required minimum "+required,required,actual));
    }
}
