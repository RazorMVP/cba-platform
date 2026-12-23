package com.cba.common.exception;

import org.springframework.http.HttpStatus;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public class CbaException extends RuntimeException {

    /**
     * One of several problems reported together, after the main error: {@code field} says where, e.g.
     * {@code lines[2]} (G1b — every line of a collection sheet that can't be saved, in one answer).
     */
    public record Detail(String code, String message, String field) implements Serializable {}

    private final String errorCode;
    private final HttpStatus httpStatus;
    private final ArrayList<Detail> details; // a serializable type: exceptions are Serializable

    public CbaException(String errorCode, String message, HttpStatus httpStatus) {
        this(errorCode, message, httpStatus, List.of());
    }

    public CbaException(String errorCode, String message, HttpStatus httpStatus, List<Detail> details) {
        super(message);
        this.errorCode = errorCode;
        this.httpStatus = httpStatus;
        this.details = new ArrayList<>(details);
    }

    public String getErrorCode() { return errorCode; }
    public HttpStatus getHttpStatus() { return httpStatus; }
    public List<Detail> getDetails() { return Collections.unmodifiableList(details); }

    // ── Common factory methods ──────────────────────────────────────

    public static CbaException notFound(String entity, Object id) {
        return new CbaException(
            entity.toUpperCase(Locale.ROOT) + "_NOT_FOUND",
            entity + " not found: " + id,
            HttpStatus.NOT_FOUND
        );
    }

    public static CbaException conflict(String code, String message) {
        return new CbaException(code, message, HttpStatus.CONFLICT);
    }

    public static CbaException badRequest(String code, String message) {
        return new CbaException(code, message, HttpStatus.BAD_REQUEST);
    }

    /** A 400 whose response lists {@code details} after the main error, each with where it applies. */
    public static CbaException badRequest(String code, String message, List<Detail> details) {
        return new CbaException(code, message, HttpStatus.BAD_REQUEST, details);
    }

    public static CbaException forbidden(String message) {
        return new CbaException("ACCESS_DENIED", message, HttpStatus.FORBIDDEN);
    }

    public static CbaException forbidden(String code, String message) {
        return new CbaException(code, message, HttpStatus.FORBIDDEN);
    }
}
