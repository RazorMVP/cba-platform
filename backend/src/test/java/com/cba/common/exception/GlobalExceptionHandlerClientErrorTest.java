package com.cba.common.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("GlobalExceptionHandler — Spring MVC client errors keep their 4xx status")
class GlobalExceptionHandlerClientErrorTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("a missing required query parameter → 400 MISSING_PARAMETER naming it")
    void missingParameter() {
        var res = handler.handleMissingParameter(new MissingServletRequestParameterException("entityType", "String"));

        assertThat(res.getStatusCode().value()).isEqualTo(400);
        var error = res.getBody().errors().get(0);
        assertThat(error.code()).isEqualTo("MISSING_PARAMETER");
        assertThat(error.field()).isEqualTo("entityType");
        assertThat(error.message()).contains("entityType");
    }

    @Test
    @DisplayName("an unknown path → 404 NOT_FOUND, the path not echoed")
    void unknownPath() {
        var res = handler.handleGeneric(new NoResourceFoundException(HttpMethod.GET, "api/v1/no-such-thing-0042"));

        assertThat(res.getStatusCode().value()).isEqualTo(404);
        var error = res.getBody().errors().get(0);
        assertThat(error.code()).isEqualTo("NOT_FOUND");
        assertThat(error.message()).doesNotContain("no-such-thing-0042");
    }

    @Test
    @DisplayName("an unsupported content type → 415 UNSUPPORTED_MEDIA_TYPE")
    void unsupportedMediaType() {
        var res = handler.handleGeneric(new HttpMediaTypeNotSupportedException(
                MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON)));

        assertThat(res.getStatusCode().value()).isEqualTo(415);
        assertThat(res.getBody().errors().get(0).code()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
    }

    @Test
    @DisplayName("anything else is still a 500 INTERNAL_ERROR")
    void otherwise500() {
        var res = handler.handleGeneric(new IllegalStateException("boom"));

        assertThat(res.getStatusCode().value()).isEqualTo(500);
        assertThat(res.getBody().errors().get(0).code()).isEqualTo("INTERNAL_ERROR");
    }
}
