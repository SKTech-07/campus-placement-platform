package edu.campus.placement.common;

import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.dao.PessimisticLockingFailureException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.ErrorResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.dao.DataIntegrityViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@RestControllerAdvice
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

    public record Field(String field, String message) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Body(Instant timestamp, int status, String error, String code, String message,
                       String path, String requestId, List<Field> fieldErrors) {}

    public static String requestId(HttpServletRequest request) {
        if (request.getAttribute("requestId") == null)
            request.setAttribute("requestId", UUID.randomUUID().toString());
        return request.getAttribute("requestId").toString();
    }

    public static Body body(HttpServletRequest r, ApiFailure e, List<Field> fields) {
        return new Body(Instant.now(), e.status.value(), e.status.getReasonPhrase(), e.code,
                e.getMessage(), r.getRequestURI(), requestId(r), fields);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Body> handle(Exception ex, HttpServletRequest request) {
        ApiFailure error;
        List<Field> fields = null;
        if (ex instanceof org.springframework.web.multipart.MaxUploadSizeExceededException) {
            error = new ApiFailure(HttpStatus.PAYLOAD_TOO_LARGE,"FILE_TOO_LARGE","Maximum file size is 5 MB");
        } else if (ex instanceof org.springframework.web.multipart.MultipartException
                || ex instanceof org.springframework.web.multipart.support.MissingServletRequestPartException) {
            error = ApiFailure.invalid("file","A multipart file is required");
            fields = List.of(new Field("file",error.getMessage()));
        } else if (ex instanceof ApiFailure e) {
            error = e;
            if (e.field != null) fields = List.of(new Field(e.field, e.getMessage()));
        } else if (ex instanceof MethodArgumentNotValidException e) {
            error = ApiFailure.invalid("request", "Invalid request fields");
            fields = e.getBindingResult().getFieldErrors().stream()
                .map(f -> new Field(f.getField(), f.getDefaultMessage())).toList();
        } else if (ex instanceof org.springframework.http.converter.HttpMessageNotReadableException) {
            error = ApiFailure.invalid("body","Invalid JSON or unsupported field");
            fields = List.of(new Field("body",error.getMessage()));
        } else if (ex instanceof DataIntegrityViolationException e) {
            String cause = String.valueOf(e.getMostSpecificCause().getMessage());
            String code = cause.contains("registration_number") ? "REGISTRATION_NUMBER_TAKEN"
                    : cause.contains("company_name") ? "COMPANY_NAME_TAKEN" : cause.contains("email") ? "EMAIL_TAKEN" : "CONFLICT";
            error = new ApiFailure(HttpStatus.CONFLICT, code, "Record conflicts with existing data");
        } else if (ex instanceof MethodArgumentTypeMismatchException mismatch) {
            error = ApiFailure.invalid(mismatch.getName(),"Unsupported parameter value");
            fields = List.of(new Field(mismatch.getName(),error.getMessage()));
        } else if (ex instanceof PessimisticLockingFailureException || ex instanceof org.springframework.dao.OptimisticLockingFailureException) {
            error = new ApiFailure(HttpStatus.CONFLICT,"CONCURRENT_MODIFICATION","Concurrent change, retry the request");
        } else if (ex instanceof ErrorResponse e) {
            HttpStatus status = HttpStatus.valueOf(e.getStatusCode().value());
            error = new ApiFailure(status, status == HttpStatus.BAD_REQUEST ? "VALIDATION_FAILED" : status.name(),
                    status.getReasonPhrase());
        } else {
            error = new ApiFailure(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Request failed");
        }
        if (ex instanceof DataIntegrityViolationException || ex instanceof PessimisticLockingFailureException
                || "CONFLICT".equals(error.code)) {
            log.warn("Conflict code={} requestId={}", error.code, requestId(request));
        }
        return ResponseEntity.status(error.status).body(body(request, error, fields));
    }
}
