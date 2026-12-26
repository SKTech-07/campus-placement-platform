package edu.campus.placement.common;

import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.models.media.*;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.Operation;
import java.util.List;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.*;

@Configuration
@SecurityScheme(name="bearerAuth",type=SecuritySchemeType.HTTP,scheme="bearer",bearerFormat="JWT")
public class ApiDocs {
    private static void profileAndDepartmentResponses(Operation operation, Content error) {
        var responses = operation.getResponses();
        for (String status : List.of("200", "201")) {
            var response = responses.get(status);
            if (response != null && response.getContent() != null) {
                var content = response.getContent();
                if (content.containsKey("*/*")) content.addMediaType("application/json", content.remove("*/*"));
            }
        }
        if (responses.containsKey("404")) {
            String missing = operation.getTags().contains("Departments") ? "Department" : "Student profile";
            responses.get("404").setDescription("NOT_FOUND — " + missing + " missing");
        }
        if (operation.getParameters() == null && operation.getRequestBody() == null) responses.remove("400");
        if (operation.getRequestBody() != null) {
            String conflict = responses.containsKey("201")
                    ? "CONFLICT — department code already exists"
                    : "CONCURRENT_MODIFICATION — lock conflict persisted after one retry";
            responses.put("409", new ApiResponse().description(conflict).content(error));
            responses.put("415", new ApiResponse().description("UNSUPPORTED_MEDIA_TYPE — send JSON").content(error));
        }
        responses.put("500", new ApiResponse().description("INTERNAL_ERROR — request failed").content(error));
    }

    @Bean OpenApiCustomizer errorContracts() {
        return spec -> {
            var error = new ObjectSchema()
                    .addProperty("timestamp",new DateTimeSchema()).addProperty("status",new IntegerSchema())
                    .addProperty("error",new StringSchema()).addProperty("code",new StringSchema())
                    .addProperty("message",new StringSchema()).addProperty("path",new StringSchema())
                    .addProperty("requestId",new StringSchema())
                    .addProperty("fieldErrors",new ArraySchema().items(new ObjectSchema()
                            .addProperty("field",new StringSchema()).addProperty("message",new StringSchema())
                            .required(List.of("field","message"))));
            error.setRequired(java.util.List.of("timestamp","status","error","code","message","path","requestId"));
            spec.getComponents().addSchemas("ApiError",error);
            spec.getPaths().forEach((path,item)->item.readOperations().forEach(op->{
                var responses=op.getResponses();
                var media=new Content().addMediaType("application/json",new MediaType()
                        .schema(new Schema<>().$ref("#/components/schemas/ApiError")));
                responses.putIfAbsent("400",new ApiResponse().description("VALIDATION_FAILED").content(media));
                if (path.endsWith("/login") || path.endsWith("/refresh") || op.getSecurity()!=null)
                    responses.putIfAbsent("401",new ApiResponse().description("UNAUTHENTICATED").content(media));
                String role=path.startsWith("/api/admin/")?"ADMIN":path.startsWith("/api/recruiters/")?"RECRUITER":
                        path.startsWith("/api/students/")?"STUDENT":path.equals("/api/drives")?"STUDENT or RECRUITER":null;
                if (role!=null) {
                    op.setDescription("Required role: "+role+". "+(op.getDescription()==null?"":op.getDescription()));
                    responses.putIfAbsent("403",new ApiResponse().description("FORBIDDEN or PASSWORD_CHANGE_REQUIRED").content(media));
                    if (path.contains("{id}") || path.contains("/me") || path.startsWith("/api/recruiters/jobs"))
                        responses.putIfAbsent("404",new ApiResponse().description("NOT_FOUND, including resources owned by a different user").content(media));
                    if (op.getRequestBody()!=null) {
                        responses.putIfAbsent("409",new ApiResponse().description("Duplicate record, invalid transition or concurrent modification").content(media));
                        if (path.contains("/jobs") || path.contains("/drives"))
                            responses.putIfAbsent("422",new ApiResponse().description("Company approval, drive status or deadline rule failed").content(media));
                    }
                }
                if (op.getTags()!=null && (op.getTags().contains("Departments") || op.getTags().contains("Student profiles"))) {
                    profileAndDepartmentResponses(op, media);
                }
                if (op.getTags()!=null && op.getTags().contains("Interviews") && op.getRequestBody()!=null) {
                    String conflicts="INVALID_STATUS_TRANSITION or CONCURRENT_MODIFICATION";
                    if (!path.endsWith("/status")) conflicts+=", INTERVIEW_CLASH";
                    responses.put("409",new ApiResponse().description(conflicts).content(media));
                }
                if (op.getTags()!=null && op.getTags().contains("Applications")) {
                    if (responses.containsKey("201")) {
                        responses.put("409",new ApiResponse().description("DUPLICATE_APPLICATION or CONCURRENT_MODIFICATION").content(media));
                        responses.put("422",new ApiResponse().description("JOB_NOT_OPEN, DEADLINE_PASSED, PROFILE_INCOMPLETE, NOT_ELIGIBLE or NO_RESUME").content(media));
                    } else if (path.endsWith("/status") || path.endsWith("/withdraw")) {
                        String conflicts="INVALID_STATUS_TRANSITION or CONCURRENT_MODIFICATION";
                        if (path.endsWith("/status")) conflicts+=", OPEN_INTERVIEWS";
                        responses.put("409",new ApiResponse().description(conflicts).content(media));
                    }
                }
                if (op.getTags()!=null && op.getTags().contains("Resumes")) {
                    responses.put("403",new ApiResponse().description("FORBIDDEN or PASSWORD_CHANGE_REQUIRED").content(media));
                    responses.put("404",new ApiResponse().description("NOT_FOUND, including inaccessible resumes").content(media));
                    responses.put("500",new ApiResponse().description("INTERNAL_ERROR").content(media));
                    if (responses.containsKey("201")) {
                        responses.put("413",new ApiResponse().description("FILE_TOO_LARGE").content(media));
                        responses.put("415",new ApiResponse().description("UNSUPPORTED_FILE_TYPE").content(media));
                        responses.put("422",new ApiResponse().description("RESUME_LIMIT_REACHED").content(media));
                    }
                    if (responses.containsKey("204"))
                        responses.put("422",new ApiResponse().description("RESUME_IN_USE").content(media));
                    if (responses.containsKey("201") || responses.containsKey("204") || path.endsWith("/default"))
                        responses.put("409",new ApiResponse().description("CONCURRENT_MODIFICATION").content(media));
                }
                if (path.endsWith("/refresh") || path.endsWith("/logout")) {
                    op.addParametersItem(new HeaderParameter().name("Origin").required(true)
                            .description("Exact allowed origin").schema(new StringSchema()));
                    responses.putIfAbsent("403",new ApiResponse().description("ORIGIN_NOT_ALLOWED").content(media));
                }
                if (path.contains("/register/"))
                    responses.putIfAbsent("409",new ApiResponse().description("EMAIL_TAKEN or REGISTRATION_NUMBER_TAKEN").content(media));
                if (path.endsWith("/login"))
                    responses.putIfAbsent("429",new ApiResponse().description("TOO_MANY_REQUESTS; Retry-After in seconds").content(media));
            }));
        };
    }
}
