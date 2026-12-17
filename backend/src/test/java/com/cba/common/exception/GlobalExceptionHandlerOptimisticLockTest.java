package com.cba.common.exception;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("GlobalExceptionHandler — a lost @Version race is a 409, not a 500")
class GlobalExceptionHandlerOptimisticLockTest {

    @Test
    @DisplayName("ObjectOptimisticLockingFailureException → 409 CONCURRENT_UPDATE")
    void optimisticLock() {
        var res = new GlobalExceptionHandler().handleOptimisticLock(
                new ObjectOptimisticLockingFailureException("MakerChecker", "id"));

        assertThat(res.getStatusCode().value()).isEqualTo(409);
        assertThat(res.getBody().errors()).singleElement()
                .satisfies(e -> assertThat(e.code()).isEqualTo("CONCURRENT_UPDATE"));
    }
}
