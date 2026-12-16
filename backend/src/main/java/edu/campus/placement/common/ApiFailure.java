package edu.campus.placement.common;

import org.springframework.http.HttpStatus;

public class ApiFailure extends RuntimeException {
    public final HttpStatus status;
    public final String code;
    public final String field;

    public ApiFailure(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    private ApiFailure(HttpStatus status, String code, String message, String field) {
        super(message);
        this.status = status;
        this.code = code;
        this.field = field;
    }

    public static ApiFailure invalid(String field, String message) {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message, field);
    }

    public static ApiFailure unauthorized() {
        return new ApiFailure(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication failed");
    }
}
