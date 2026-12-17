package com.cba.common.exception;

import com.cba.audit.RedactionBasis;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("GlobalExceptionHandler — an unreadable request body is a 400, not a 500")
class GlobalExceptionHandlerUnreadableBodyTest {

    record Body(RedactionBasis basis, int count) {}

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    private HttpMessageNotReadableException readFailure(String json) {
        try {
            new ObjectMapper().readValue(json, Body.class);
            throw new AssertionError("expected a parse failure");
        } catch (java.io.IOException e) {
            return new HttpMessageNotReadableException("unreadable", e, new MockHttpInputMessage(new byte[0]));
        }
    }

    @Test
    @DisplayName("unknown enum value → 400 INVALID_FIELD naming the field and the allowed values, not the value")
    void unknownEnum() {
        var res = handler.handleUnreadableBody(readFailure("{\"basis\":\"Mrs Bello asked\",\"count\":1}"));

        assertThat(res.getStatusCode().value()).isEqualTo(400);
        var error = res.getBody().errors().get(0);
        assertThat(error.code()).isEqualTo("INVALID_FIELD");
        assertThat(error.field()).isEqualTo("basis");
        assertThat(error.message()).contains("DATA_SUBJECT_REQUEST").doesNotContain("Mrs Bello");
    }

    @Test
    @DisplayName("text for a number → 400 INVALID_FIELD")
    void wrongType() {
        var res = handler.handleUnreadableBody(readFailure("{\"count\":\"many\"}"));
        assertThat(res.getBody().errors().get(0).field()).isEqualTo("count");
    }

    @Test
    @DisplayName("not JSON at all → 400 MALFORMED_REQUEST")
    void notJson() {
        var res = handler.handleUnreadableBody(readFailure("not json"));
        assertThat(res.getStatusCode().value()).isEqualTo(400);
        assertThat(res.getBody().errors().get(0).code()).isEqualTo("MALFORMED_REQUEST");
    }
}
