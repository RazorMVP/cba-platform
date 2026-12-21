package com.cba.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * GL posting PR 3f (plan docs/plans/2026-12-21-gl-pr3-term-deposits.md): the separate fixed / recurring deposit
 * module. Term deposits have run on the deposit-account engine since 3a (fixed) and 3e (recurring); the old module
 * had taken no new applications since A.2 (410).
 *
 * <p>Commit A pinned that its endpoints answered and its tables and number sequences existed. Now they are gone
 * (V82), and V82 refuses to drop a table that still holds a row.
 */
@DisplayName("PR 3f — the old fixed / recurring deposit module is gone")
class OldDepositModuleIT extends AbstractIntegrationTest {

    @Autowired TestRestTemplate rest;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;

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
    @DisplayName("its endpoints answer 404")
    void endpointsGone() {
        for (String path : PATHS) {
            ResponseEntity<String> r = rest.getForEntity(path, String.class);
            assertThat(r.getStatusCode().value()).as(path + " → " + r.getBody()).isEqualTo(404);
        }
    }

    @Test
    @DisplayName("its tables and number sequences are dropped")
    void tablesDropped() {
        for (String t : TABLES) assertThat(exists(t)).as(t).isFalse();
        for (String s : SEQUENCES) assertThat(exists(s)).as(s).isFalse();
    }

    @Test
    @DisplayName("V82 refuses to drop a table that still holds a row")
    void refusesNonEmpty() throws Exception {
        String sql = new ClassPathResource("db/migration/V82__drop_old_term_deposit_module.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        String check = sql.substring(sql.indexOf("DO $$"), sql.indexOf("END $$;") + "END $$;".length());
        // The check alone, against a stand-in table — rolled back, so the schema is untouched.
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.execute("CREATE TABLE public.fixed_deposit_accounts (id int)");
            jdbc.execute("INSERT INTO public.fixed_deposit_accounts VALUES (1)");
            jdbc.execute(check);
        })).hasMessageContaining("V82: fixed_deposit_accounts still has 1 row(s)");
        assertThat(exists("fixed_deposit_accounts")).isFalse();

        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.execute("CREATE TABLE public.fixed_deposit_accounts (id int)");
            jdbc.execute(check); // empty: passes
        });
        assertThat(exists("fixed_deposit_accounts")).isFalse();
    }
}
