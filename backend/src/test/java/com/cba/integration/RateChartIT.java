package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.AccountType;
import com.cba.account.dto.OpenAccountRequest;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.TermDepositService;
import com.cba.cob.CobJobDefinition;
import com.cba.common.time.BankTime;
import com.cba.product.LockInFrequencyType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Deposit open items R (plan {@code docs/plans/2026-12-21-deposit-open-items.md}, R1a/R2a): rate charts on term
 * deposit products. Every test makes its own product, so no chart reaches the demo products other tests book from.
 */
@DisplayName("Deposit open items R — rate charts")
class RateChartIT extends AbstractIntegrationTest {

    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final LocalDate START = LocalDate.of(2025, 12, 21);
    static final LocalDate MATURITY = LocalDate.of(2026, 12, 21);

    @Autowired AccountService accountService;
    @Autowired TermDepositService termDepositService;
    @Autowired JdbcTemplate jdbc;
    @Autowired JobLauncher jobLauncher;
    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired @Qualifier("termDepositMaturityBatchJob") Job maturityJob;

    /** Up to 6 months: 5 % to 1,000,000, 5.5 % above; longer: 7 %. */
    static List<Map<String, Object>> bandedSlabs() {
        return List.of(slab(0, 6, null, 1_000_000, "5.00"), slab(0, 6, 1_000_000, null, "5.50"),
                slab(6, null, null, null, "7.00"));
    }

    @Test
    @DisplayName("a deposit books the rate of its term and amount band; the quote says the same; the term records the chart")
    void opensAtTheBandRate() throws Exception {
        UUID product = fdProduct();
        JsonNode chart = createChart(product, chartBody("2026 rate sheet", "MONTHS", "2020-01-01", null, bandedSlabs()));
        String chartId = chart.get("id").asText();
        assertThat(chart.get("inUse").asBoolean()).isFalse();
        assertThat(chart.get("slabs")).hasSize(3);

        JsonNode small = quote(product, "5000", 3, "MONTHS", null);
        assertThat(small.get("rate").decimalValue()).isEqualByComparingTo("5.00");
        assertThat(small.get("source").asText()).isEqualTo("RATE_CHART");
        assertThat(small.get("rateChartId").asText()).isEqualTo(chartId);
        assertThat(quote(product, "2000000", 3, "MONTHS", null).get("rate").decimalValue())
                .as("over 1,000,000").isEqualByComparingTo("5.50");
        assertThat(quote(product, "1000000", 3, "MONTHS", null).get("rate").decimalValue())
                .as("up to and including 1,000,000").isEqualByComparingTo("5.00");
        assertThat(quote(product, "5000", 6, "MONTHS", null).get("rate").decimalValue())
                .as("up to and including 6 months").isEqualByComparingTo("5.00");
        assertThat(quote(product, "5000", 7, "MONTHS", null).get("rate").decimalValue()).isEqualByComparingTo("7.00");
        assertThat(quote(product, "5000", 200, "DAYS", null).get("rate").decimalValue())
                .as("200 days ends after 6 months: compared by the date the term ends").isEqualByComparingTo("7.00");

        UUID customer = activeCustomer();
        ResponseEntity<String> opened = send(HttpMethod.POST, "/api/v1/accounts", body("customerId", customer,
                "productId", product, "accountType", "FIXED_DEPOSIT", "depositAmount", 5000, "depositPeriod", 12,
                "depositPeriodType", "MONTHS", "maturityInstruction", "HOLD"));
        assertThat(opened.getStatusCode().value()).as(opened.getBody()).isEqualTo(201);
        JsonNode term = json.readTree(opened.getBody()).get("data").get("term");
        assertThat(term.get("bookedRate").decimalValue()).isEqualByComparingTo("7.00");
        assertThat(term.get("rateChartId").asText()).isEqualTo(chartId);
        String account = json.readTree(opened.getBody()).get("data").get("id").asText();
        assertThat(jdbc.queryForObject("""
                SELECT new_values::jsonb ->> 'rateChartId' FROM audit_log WHERE entity_id = ? AND action = 'OPENED'""",
                String.class, account)).isEqualTo(chartId);
    }

    @Test
    @DisplayName("a chart in force with no band for the deposit refuses it (RATE_NOT_AVAILABLE), on opening and on the quote")
    void noBandRefuses() throws Exception {
        UUID product = fdProduct();
        createChart(product, chartBody("Short only", "MONTHS", "2020-01-01", null,
                List.of(slab(0, 6, null, null, "5.00"))));

        assertThat(quoteError(product, "5000", 12, "MONTHS")).isEqualTo("RATE_NOT_AVAILABLE");
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts", body("customerId", activeCustomer(),
                "productId", product, "accountType", "FIXED_DEPOSIT", "depositAmount", 5000, "depositPeriod", 12,
                "depositPeriodType", "MONTHS", "maturityInstruction", "HOLD"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        assertThat(errorCode(r)).isEqualTo("RATE_NOT_AVAILABLE");
    }

    @Test
    @DisplayName("no chart in force: the product's rate; a chart from tomorrow prices only deposits from tomorrow")
    void noChartInForceUsesProductRate() throws Exception {
        UUID product = fdProduct();
        LocalDate tomorrow = BankTime.today().plusDays(1);
        createChart(product, chartBody("From tomorrow", "MONTHS", tomorrow.toString(), null, bandedSlabs()));

        JsonNode today = quote(product, "5000", 12, "MONTHS", null);
        assertThat(today.get("rate").decimalValue()).isEqualByComparingTo("4.00");
        assertThat(today.get("source").asText()).isEqualTo("PRODUCT");
        assertThat(today.get("rateChartId").isNull()).isTrue();
        assertThat(quote(product, "5000", 12, "MONTHS", tomorrow.toString()).get("rate").decimalValue())
                .isEqualByComparingTo("7.00");
    }

    @Test
    @DisplayName("refused: overlapping slabs, overlapping charts, a bad band, bad dates, a savings product")
    void chartRules() throws Exception {
        UUID product = fdProduct();
        assertThat(chartError(product, chartBody("Overlap", "MONTHS", "2020-01-01", null,
                List.of(slab(0, 6, null, null, "5"), slab(3, 12, null, null, "6"))))).isEqualTo("OVERLAPPING_SLABS");
        assertThat(chartError(product, chartBody("Amounts overlap", "MONTHS", "2020-01-01", null,
                List.of(slab(0, 6, null, 5000, "5"), slab(0, 6, 4000, null, "6"))))).isEqualTo("OVERLAPPING_SLABS");
        assertThat(chartError(product, chartBody("Backwards", "MONTHS", "2020-01-01", null,
                List.of(slab(6, 3, null, null, "5"))))).isEqualTo("INVALID_RATE_SLAB");
        assertThat(chartError(product, chartBody("Dates", "MONTHS", "2021-01-01", "2020-01-01",
                List.of(slab(0, null, null, null, "5"))))).isEqualTo("INVALID_DATES");

        createChart(product, chartBody("2020", "MONTHS", "2020-01-01", "2020-12-31", List.of(slab(0, null, null, null, "5"))));
        assertThat(chartError(product, chartBody("Overlaps 2020", "MONTHS", "2020-06-01", null,
                List.of(slab(0, null, null, null, "6"))))).isEqualTo("OVERLAPPING_CHARTS");
        createChart(product, chartBody("2021 on", "MONTHS", "2021-01-01", null, List.of(slab(0, null, null, null, "6"))));

        String sn = "S" + UUID.randomUUID().toString().substring(0, 3).toUpperCase();
        UUID savings = created("/api/v1/deposit-products", body("name", "Savings " + sn, "shortName", sn,
                "accountType", "SAVINGS", "currencyCode", "USD", "interestRate", 1));
        assertThat(chartError(savings, chartBody("No", "MONTHS", "2020-01-01", null,
                List.of(slab(0, null, null, null, "5"))))).isEqualTo("RATE_CHART_NOT_ALLOWED");
    }

    @Test
    @DisplayName("a chart a deposit booked from can't be deleted or have its bands rewritten; it can be renamed and ended")
    void chartInUse() throws Exception {
        UUID product = fdProduct();
        String chartId = createChart(product, chartBody("In use", "MONTHS", "2020-01-01", null, bandedSlabs()))
                .get("id").asText();
        String path = "/api/v1/deposit-products/" + product + "/rate-charts/" + chartId;
        accountService.openAccount(new OpenAccountRequest(activeCustomer(), product, AccountType.FIXED_DEPOSIT, null,
                new BigDecimal("5000.00"), 12, LockInFrequencyType.MONTHS, DepositAccountTerm.MaturityInstruction.HOLD, null));

        JsonNode listed = get("/api/v1/deposit-products/" + product + "/rate-charts").get(0);
        assertThat(listed.get("inUse").asBoolean()).isTrue();

        ResponseEntity<String> delete = send(HttpMethod.DELETE, path, null);
        assertThat(delete.getStatusCode().value()).isEqualTo(409);
        assertThat(errorCode(delete)).isEqualTo("RATE_CHART_IN_USE");

        assertThat(status(send(HttpMethod.PUT, path, chartBody("In use", "MONTHS", "2020-01-01", null,
                List.of(slab(0, 6, null, 1_000_000, "5.00"), slab(0, 6, 1_000_000, null, "5.50"),
                        slab(6, null, null, null, "7.25")))))).as("a rate changed").isEqualTo(409);
        assertThat(status(send(HttpMethod.PUT, path, chartBody("In use", "MONTHS", "2020-02-01", null, bandedSlabs()))))
                .as("effectiveFrom moved").isEqualTo(409);
        assertThat(status(send(HttpMethod.PUT, path, chartBody("In use", "MONTHS", "2020-01-01",
                BankTime.today().minusDays(1).toString(), bandedSlabs())))).as("ended before today").isEqualTo(409);

        ResponseEntity<String> ended = send(HttpMethod.PUT, path, chartBody("2026 rate sheet (closed)", "MONTHS",
                "2020-01-01", BankTime.today().toString(), bandedSlabs()));
        assertThat(ended.getStatusCode().value()).as(ended.getBody()).isEqualTo(200);
        JsonNode updated = json.readTree(ended.getBody()).get("data");
        assertThat(updated.get("name").asText()).isEqualTo("2026 rate sheet (closed)");
        assertThat(updated.get("effectiveTo").asText()).isEqualTo(BankTime.today().toString());

        String unused = createChart(product, chartBody("Next", "MONTHS", BankTime.today().plusDays(1).toString(), null,
                List.of(slab(0, null, null, null, "6")))).get("id").asText();
        assertThat(status(send(HttpMethod.DELETE, "/api/v1/deposit-products/" + product + "/rate-charts/" + unused, null)))
                .isEqualTo(200);
        assertThat(get("/api/v1/deposit-products/" + product + "/rate-charts")).hasSize(1);
    }

    @Test
    @DisplayName("a recurring deposit is matched on instalment × instalments: 100 a month for 12 months is the 1,200 band")
    void recurringMatchesOnTotal() throws Exception {
        String sn = "R" + UUID.randomUUID().toString().substring(0, 3).toUpperCase();
        UUID product = created("/api/v1/deposit-products", body("name", "RD " + sn, "shortName", sn,
                "accountType", "RECURRING_DEPOSIT", "currencyCode", "USD", "interestRate", 4,
                "recurringFrequency", 1, "recurringFrequencyType", "MONTHS"));
        createChart(product, chartBody("RD sheet", "MONTHS", "2020-01-01", null,
                List.of(slab(0, null, null, 1000, "4.50"), slab(0, null, 1000, null, "6.00"))));

        JsonNode q = quote(product, "100", 12, "MONTHS", null);
        assertThat(q.get("bandAmount").decimalValue()).isEqualByComparingTo("1200");
        assertThat(q.get("rate").decimalValue()).isEqualByComparingTo("6.00");
        assertThat(quote(product, "100", 6, "MONTHS", null).get("rate").decimalValue())
                .as("600 is the lower band").isEqualByComparingTo("4.50");

        ResponseEntity<String> opened = send(HttpMethod.POST, "/api/v1/accounts", body("customerId", activeCustomer(),
                "productId", product, "accountType", "RECURRING_DEPOSIT", "instalmentAmount", 100, "depositPeriod", 12,
                "depositPeriodType", "MONTHS", "maturityInstruction", "HOLD"));
        assertThat(opened.getStatusCode().value()).as(opened.getBody()).isEqualTo(201);
        assertThat(json.readTree(opened.getBody()).get("data").get("term").get("bookedRate").decimalValue())
                .isEqualByComparingTo("6.00");
    }

    @Test
    @DisplayName("renewal books the chart in force on the maturity date, on the renewed amount; no band falls back to HOLD")
    void renewalUsesTheMaturityDayChart() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "20000.00");

        // Product rate 4 % to maturity (no chart in force today); on the maturity date a chart with amount bands.
        UUID renews = fdProduct();
        String chartId = createChart(renews, chartBody("Maturity day", "MONTHS", MATURITY.toString(), MATURITY.toString(),
                List.of(slab(0, null, null, 5000, "7.00"), slab(0, null, 5000, null, "8.00")))).get("id").asText();
        UUID fd = runningDeposit(customer, renews, savings,
                DepositAccountTerm.MaturityInstruction.RENEW_PRINCIPAL_AND_INTEREST);

        // A second product whose maturity-day chart has no band for 12 months: the renewal can't be priced.
        UUID shortOnly = fdProduct();
        createChart(shortOnly, chartBody("Short only", "MONTHS", MATURITY.toString(), MATURITY.toString(),
                List.of(slab(0, 6, null, null, "5.00"))));
        UUID held = runningDeposit(customer, shortOnly, savings,
                DepositAccountTerm.MaturityInstruction.RENEW_PRINCIPAL_AND_INTEREST);

        assertThat(jobLauncher.run(maturityJob, CobJobDefinition.parameters(MATURITY)).getStatus())
                .isEqualTo(BatchStatus.COMPLETED);

        Map<String, Object> next = jdbc.queryForMap("""
                SELECT * FROM deposit_account_terms WHERE account_id = ? ORDER BY renewal_count DESC LIMIT 1""", fd);
        assertThat((BigDecimal) next.get("principal")).as("5,000 + 200 − 20 tax").isEqualByComparingTo("5180");
        assertThat((BigDecimal) next.get("booked_rate")).as("over 5,000 on the maturity day's chart")
                .isEqualByComparingTo("8.00");
        assertThat(next.get("rate_chart_id").toString()).isEqualTo(chartId);

        assertThat(jdbc.queryForObject("SELECT status FROM deposit_account_terms WHERE account_id = ? ORDER BY created_at LIMIT 1",
                String.class, held)).isEqualTo("MATURED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM deposit_account_terms WHERE account_id = ?",
                Integer.class, held)).as("not renewed").isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT new_values::jsonb ->> 'fallbackReason' FROM audit_log
                WHERE entity_id = ? AND action = 'TERM_MATURED' ORDER BY changed_at DESC LIMIT 1""",
                String.class, held.toString())).isEqualTo("RATE_NOT_AVAILABLE");
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** A USD fixed deposit product at 4 %, no term or amount range, of its own. */
    UUID fdProduct() throws Exception {
        String sn = "F" + UUID.randomUUID().toString().substring(0, 3).toUpperCase();
        return created("/api/v1/deposit-products", body("name", "FD " + sn, "shortName", sn,
                "accountType", "FIXED_DEPOSIT", "currencyCode", "USD", "interestRate", 4));
    }

    /** A funded 12-month USD deposit of 5,000, moved back so it runs {@link #START} → {@link #MATURITY}. */
    UUID runningDeposit(UUID customer, UUID product, UUID funding, DepositAccountTerm.MaturityInstruction instruction) {
        UUID fd = accountService.openAccount(new OpenAccountRequest(customer, product, AccountType.FIXED_DEPOSIT,
                null, new BigDecimal("5000.00"), 12, LockInFrequencyType.MONTHS, instruction, null)).id();
        accountService.approveAccount(fd);
        termDepositService.activate(fd, new TermDepositService.ActivateRequest(funding, null), "it");
        jdbc.update("""
                UPDATE deposit_account_terms SET start_date = ?, maturity_date = ?, interest_accrued_through = ?,
                       interest_accrued = 0 WHERE account_id = ?""", START, MATURITY, START, fd);
        return fd;
    }

    UUID activeCustomer() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Rate', 'DEMO_ENC:Chart', 'DEMO_ENC:rc@example.com',
                        'DEMO_ENC:+234 000 000 0006', DATE '1990-01-01', 'ACTIVE', 'r-it')""",
                id, "RC-" + id.toString().substring(0, 8));
        return id;
    }

    UUID savings(UUID customer, String balance) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, 'USD', DATE '2025-01-01', 'r-it')""",
                id, "RC-SAV-" + id.toString().substring(0, 6), customer, USD_SAVINGS_PRODUCT, new BigDecimal(balance));
        return id;
    }

    static Map<String, Object> slab(int over, Integer upTo, Integer amountOver, Integer amountUpTo, String rate) {
        return body("termOver", over, "termUpTo", upTo, "amountOver", amountOver, "amountUpTo", amountUpTo,
                "annualRate", new BigDecimal(rate));
    }

    static Map<String, Object> chartBody(String name, String termType, String from, String to,
                                         List<Map<String, Object>> slabs) {
        return body("name", name, "termType", termType, "effectiveFrom", from, "effectiveTo", to, "slabs", slabs);
    }

    JsonNode createChart(UUID product, Map<String, Object> chart) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/deposit-products/" + product + "/rate-charts", chart);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(201);
        return json.readTree(r.getBody()).get("data");
    }

    String chartError(UUID product, Map<String, Object> chart) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/deposit-products/" + product + "/rate-charts", chart);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        return errorCode(r);
    }

    JsonNode quote(UUID product, String amount, int period, String type, String date) throws Exception {
        return get("/api/v1/deposit-products/" + product + "/rate?amount=" + amount + "&period=" + period
                + "&periodType=" + type + (date == null ? "" : "&date=" + date));
    }

    String quoteError(UUID product, String amount, int period, String type) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.GET, "/api/v1/deposit-products/" + product + "/rate?amount=" + amount
                + "&period=" + period + "&periodType=" + type, null);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        return errorCode(r);
    }

    UUID created(String path, Object body) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, path, body);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isIn(200, 201);
        return UUID.fromString(json.readTree(r.getBody()).get("data").get("id").asText());
    }

    JsonNode get(String path) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.GET, path, null);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        return json.readTree(r.getBody()).get("data");
    }

    static int status(ResponseEntity<String> r) {
        return r.getStatusCode().value();
    }

    String errorCode(ResponseEntity<String> response) throws Exception {
        return json.readTree(response.getBody()).get("errors").get(0).get("code").asText();
    }

    ResponseEntity<String> send(HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    static Map<String, Object> body(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }
}
