package ai.researchworkspace.common.web;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.ErrorCodes;
import ai.researchworkspace.common.domain.RateLimitedException;
import jakarta.validation.ConstraintViolationException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Renders every error as RFC 9457 {@code application/problem+json} with a stable {@code code}
 * (blueprint Ch.20.1-20.2):
 *
 * <pre>{ "type": "urn:rw:error:CODE", "title": ..., "status": ..., "detail": ..., "code": "CODE", "errors": [...] }</pre>
 *
 * <p>Spring MVC's own exceptions (404 route, 405, malformed JSON, ...) pass through
 * {@link #handleExceptionInternal} so they get the same shape.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {
    static final String TYPE_PREFIX = "urn:rw:error:";
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Object> handleApi(ApiException ex) {
        ResponseEntity<Object> response = problem(HttpStatusCode.valueOf(ex.status()), ex.code(), ex.getMessage(), null);
        if (response.getBody() instanceof ProblemDetail body) {
            ex.properties().forEach(body::setProperty);
        }
        if (ex instanceof RateLimitedException limited) {
            return ResponseEntity.status(response.getStatusCode())
                    .header(HttpHeaders.RETRY_AFTER, Long.toString(limited.retryAfterSeconds()))
                    .body(response.getBody());
        }
        return response;
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<Object> handleConstraintViolation(ConstraintViolationException ex) {
        List<Map<String, String>> errors = ex.getConstraintViolations().stream()
                .map(v -> Map.of("field", String.valueOf(v.getPropertyPath()), "message", v.getMessage()))
                .toList();
        return problem(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED, "Request validation failed", errors);
    }

    /** Last resort: never leak internals; the stack trace goes to the log only. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> handleUnexpected(Exception ex) {
        log.error("Unhandled exception", ex);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCodes.INTERNAL, "An unexpected error occurred", null);
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            errors.add(Map.of("field", fe.getField(), "message", message(fe)));
        }
        ex.getBindingResult().getGlobalErrors()
                .forEach(ge -> errors.add(Map.of("field", ge.getObjectName(), "message", message(ge))));
        return problem(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED, summary(errors), errors);
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, String>> errors = new ArrayList<>();
        ex.getParameterValidationResults().forEach(r -> r.getResolvableErrors().forEach(err -> errors.add(Map.of(
                "field", r.getMethodParameter().getParameterName() == null
                        ? "parameter" : r.getMethodParameter().getParameterName(),
                "message", message(err)))));
        return problem(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED, summary(errors), errors);
    }

    /** Normalises Spring MVC's built-in problem responses to our type/code convention. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        int status = statusCode.value();
        String code = ErrorCodes.forStatus(status);
        String detail = body instanceof ProblemDetail pd && pd.getDetail() != null ? pd.getDetail() : null;
        if (status == 400 && detail == null) {
            detail = "Malformed or unreadable request";
        }
        ResponseEntity<Object> response = problem(statusCode, code, detail, null);
        return ResponseEntity.status(statusCode).headers(headers).body(response.getBody());
    }

    private static ResponseEntity<Object> problem(HttpStatusCode status, String code, String detail,
                                                  List<Map<String, String>> errors) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setType(URI.create(TYPE_PREFIX + code));
        HttpStatus known = HttpStatus.resolve(status.value());
        body.setTitle(known != null ? known.getReasonPhrase() : "Error");
        body.setProperty("code", code);
        if (errors != null && !errors.isEmpty()) {
            body.setProperty("errors", errors);
        }
        return ResponseEntity.status(status).body(body);
    }

    private static String message(MessageSourceResolvable error) {
        return error.getDefaultMessage() == null ? "invalid" : error.getDefaultMessage();
    }

    private static String summary(List<Map<String, String>> errors) {
        if (errors.isEmpty()) {
            return "Request validation failed";
        }
        Map<String, String> first = errors.getFirst();
        return first.get("field") + " " + first.get("message")
                + (errors.size() > 1 ? " (and " + (errors.size() - 1) + " more)" : "");
    }
}
