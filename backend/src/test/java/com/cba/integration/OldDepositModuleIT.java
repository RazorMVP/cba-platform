package com.cba.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GL posting PR 3f (plan docs/plans/2026-12-21-gl-pr3-term-deposits.md): the separate fixed / recurring deposit
 * module. Term deposits have run on the deposit-account engine since 3a (fixed) and 3e (recurring); the old module
 * has taken no new applications since A.2 (410).
 *
 * <p>Commit A pins what is still there: its product and account endpoints answer, and its tables and number
 * sequences exist.
 */
@DisplayName("PR 3f — the old fixed / recurring deposit module")
class OldDepositModuleIT extends AbstractIntegrationTest {

    @Autowired TestRestTemplate rest;
    @Autowired JdbcTemplate jdbc;

    private static final String[] PATHS = {
            "/api/v1/fixeddepositproducts", "/api/v1/fixeddepositaccounts",
            "/api/v1/recurringdepositproducts", "/api/v1/recurringdepositaccounts",
    };
    private static final String[] TABLES = {
            "fixed_deposit_products", "fixed_deposit_accounts", "recurring_deposit_products",
            "recurring_deposit_accounts", "deposit_account_transactions",
    };
    private static final String[] SEQUENCES = {"fixed_deposit_number_seq", "recurring_deposit_number_seq"};

    private boolean exists(String relation) {
        return jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, "public." + relation);
    }

    @Test
    @DisplayName("its endpoints still answer")
    void endpointsAnswer() {
        for (String path : PATHS) {
            ResponseEntity<String> r = rest.getForEntity(path, String.class);
            assertThat(r.getStatusCode().value()).as(path + " → " + r.getBody()).isEqualTo(200);
        }
    }

    @Test
    @DisplayName("its tables and number sequences still exist")
    void tablesExist() {
        for (String t : TABLES) assertThat(exists(t)).as(t).isTrue();
        for (String s : SEQUENCES) assertThat(exists(s)).as(s).isTrue();
    }
}
