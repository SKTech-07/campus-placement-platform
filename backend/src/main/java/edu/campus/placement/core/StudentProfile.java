package edu.campus.placement.core;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.jpa.repository.Query;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

@Entity @Table(name="student_profiles")
class StudentProfile extends Audited {
    Long userId;
    String registrationNumber;
    String phone;
    Long departmentId;
    String degree;
    Short graduationYear;
    @Column(precision=4,scale=2) BigDecimal cgpa;
    @Column(precision=5,scale=2) BigDecimal tenthPercentage;
    @Column(precision=5,scale=2) BigDecimal twelfthPercentage;
    Short activeBacklogs;
    @Column(columnDefinition="text") String skills;
    boolean academicVerified;
    @Column(columnDefinition="datetime(3)") Instant verifiedAt;
    Long verifiedBy;

    @Schema(name="StudentProfileFields")
    record Fields(@Schema(types={"string","null"}, description="Indian mobile number with ten digits and optional +91 prefix")
                  @Pattern(regexp="(?:\\+91)?[6-9]\\d{9}") String phone,
                  @Schema(types={"integer","null"}, description="Active department ID or the current assignment") Long departmentId,
                  @Schema(types={"string","null"}) @Size(max=100) String degree,
                  @Schema(types={"integer","null"}, description="Current college calendar year through eight years ahead") Short graduationYear,
                  @DecimalMin("0") @DecimalMax("10") @Digits(integer=2,fraction=2)
                  @Schema(types={"number","null"}, multipleOf=0.01) BigDecimal cgpa,
                  @DecimalMin("0") @DecimalMax("100") @Digits(integer=3,fraction=2)
                  @Schema(types={"number","null"}, multipleOf=0.01) BigDecimal tenthPercentage,
                  @DecimalMin("0") @DecimalMax("100") @Digits(integer=3,fraction=2)
                  @Schema(types={"number","null"}, multipleOf=0.01) BigDecimal twelfthPercentage,
                  @Schema(types={"integer","null"}, description="Whole number of active backlogs, supplied as a JSON integer", maximum="32767")
                  @JsonDeserialize(using = BacklogCountDeserializer.class) @PositiveOrZero Short activeBacklogs,
                  @Schema(types={"string","null"}, description="Comma-separated skills") @Size(max=2000) String skills) {}

    static final class BacklogCountDeserializer extends ValueDeserializer<Short> {
        @Override
        public Short deserialize(JsonParser parser, DeserializationContext context) {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Short.class, "activeBacklogs requires a whole number");
            }
            return parser.getShortValue();
        }
    }

    List<String> missing() {
        var missing=new ArrayList<String>();
        if (phone==null) missing.add("phone");
        if (departmentId==null) missing.add("departmentId");
        if (degree==null || degree.isBlank()) missing.add("degree");
        if (graduationYear==null) missing.add("graduationYear");
        if (cgpa==null) missing.add("cgpa");
        if (tenthPercentage==null) missing.add("tenthPercentage");
        if (twelfthPercentage==null) missing.add("twelfthPercentage");
        if (activeBacklogs==null) missing.add("activeBacklogs");
        return missing;
    }
    private static boolean same(BigDecimal a,BigDecimal b) { return a==null ? b==null : b!=null && a.compareTo(b)==0; }
    void update(Fields f) {
        if (!Objects.equals(departmentId,f.departmentId) || !Objects.equals(degree,f.degree) ||
                !Objects.equals(graduationYear,f.graduationYear) || !same(cgpa,f.cgpa) ||
                !same(tenthPercentage,f.tenthPercentage) || !same(twelfthPercentage,f.twelfthPercentage) ||
                !Objects.equals(activeBacklogs,f.activeBacklogs)) verify(false,null,null);
        phone=f.phone; departmentId=f.departmentId; degree=f.degree; graduationYear=f.graduationYear;
        cgpa=f.cgpa; tenthPercentage=f.tenthPercentage; twelfthPercentage=f.twelfthPercentage;
        activeBacklogs=f.activeBacklogs; skills=f.skills;
    }
    void verify(boolean value,Long actor,Instant when) {
        academicVerified=value; verifiedBy=value?actor:null; verifiedAt=value?when:null;
    }
    @Schema(name="StudentProfileView")
    record View(@Schema(description="Student profile ID") long id,
                @Schema(description="Student account ID") long userId,
                String registrationNumber,String fullName,String email,
                @JsonUnwrapped Fields fields,
                @Schema(description="True when all editable fields except skills are present") boolean complete,
                boolean academicVerified,
                @Schema(types={"integer","null"}, description="Verifying administrator account ID, null when unverified") Long verifiedBy,
                @Schema(types={"string","null"}, description="UTC verification time, null when unverified") Instant verifiedAt) {}
    View view(String name,String email) {
        return new View(id,userId,registrationNumber,name,email,new Fields(phone,departmentId,degree,graduationYear,
            cgpa,tenthPercentage,twelfthPercentage,activeBacklogs,skills),missing().isEmpty(),academicVerified,verifiedBy,verifiedAt);
    }
}

interface Profiles extends JpaRepository<StudentProfile,Long> {
    record AccountDetails(String fullName, String email) {}

    @Query(value = "SELECT full_name, email FROM users WHERE id = :userId", nativeQuery = true)
    Optional<AccountDetails> accountDetails(long userId);

    Optional<StudentProfile> findByUserId(long id);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select p from StudentProfile p where p.userId=:userId")
    Optional<StudentProfile> lockOwn(long userId);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select p from StudentProfile p where p.id=:id")
    Optional<StudentProfile> lockProfile(long id);
}
