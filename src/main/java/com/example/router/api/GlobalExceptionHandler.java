package com.example.router.api;

import jakarta.validation.ConstraintViolationException;
import java.net.URI;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final String ERROR_CODE_INVALID_REQUEST = "ROUTER_INVALID_REQUEST";
    private static final String ERROR_CODE_VALIDATION_FAILED = "ROUTER_VALIDATION_FAILED";
    private static final String ERROR_CODE_INTERNAL_ERROR = "ROUTER_INTERNAL_ERROR";

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail badRequestBody(HttpMessageNotReadableException ex) {
        // Parsing failures: malformed JSON, enum coercion failures, and similar deserialization problems.
        return problem(HttpStatus.BAD_REQUEST, "Invalid request body", ERROR_CODE_INVALID_REQUEST);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, ConstraintViolationException.class})
    public ProblemDetail validationFailure(Exception ex) {
        // Validation failures: request parsed successfully, but bean constraints were violated.
        return problem(HttpStatus.BAD_REQUEST, "Request validation failed", ERROR_CODE_VALIDATION_FAILED);
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception ex) {
        log.error("Unhandled API exception", ex);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected internal error", ERROR_CODE_INTERNAL_ERROR);
    }

    private ProblemDetail problem(HttpStatus status, String detail, String errorCode) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(status.getReasonPhrase());
        problem.setType(URI.create("urn:adaptive-traffic-router:error:" + errorCode.toLowerCase()));
        problem.setProperty("errorCode", errorCode);
        return problem;
    }
}
