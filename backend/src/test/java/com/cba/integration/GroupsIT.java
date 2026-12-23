package com.cba.integration;

import com.cba.common.exception.CbaException;
import com.cba.group.GroupService;
import com.cba.group.dto.GroupRequest;
import com.cba.loan.LoanService;
import com.cba.loan.dto.LoanApplicationRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Restyle 3a-4a: the groups and centers screens had never worked against the backend — no members list, no
 * counts, activate on a path that didn't exist, center tabs on endpoints that didn't exist, and collection sheets
 * and GLIM accounts returned as entities (with the customer record attached). This proves the contract over HTTP.
 */
class GroupsIT extends AbstractIntegrationTest {

    static final UUID MAIN_BRANCH = UUID.fromString("10000000-0000-0000-0000-000000000002");
    static final UUID SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired LoanService loanService;
    @Autowired GroupService groupService;
    @Autowired TransactionTemplate tx;

    @Test
    @DisplayName("members: listed with name, number and joining date; counted; a removed member can join again")
    void members() throws Exception {
        UUID group = group(null);
        UUID ada = customer("Ada", "Obi");
        UUID bola = customer("Bola", "Ade");
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + ada, null);
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + bola, null);

        JsonNode members = ok(HttpMethod.GET, "/api/v1/groups/" + group + "/members", null);
        assertThat(members).hasSize(2);
        JsonNode first = members.get(0);
        assertThat(first.get("customerName").asText()).isEqualTo("Ada Obi"); // by name
        assertThat(first.get("customerNumber").asText()).startsWith("GRP-");
        assertThat(first.get("groupId").asText()).isEqualTo(group.toString());
        assertThat(first.get("joinedDate").asText()).isNotBlank();
        assertThat(first.has("email")).isFalse();
        assertThat(ok(HttpMethod.GET, "/api/v1/groups/" + group, null).get("memberCount").asInt()).isEqualTo(2);
        assertThat(listed(group).get("memberCount").asInt()).isEqualTo(2);

        assertThat(error(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + ada, 400)).isEqualTo("MEMBER_EXISTS");
        ok(HttpMethod.DELETE, "/api/v1/groups/" + group + "/members/" + ada, null);
        assertThat(ok(HttpMethod.GET, "/api/v1/groups/" + group, null).get("memberCount").asInt()).isEqualTo(1);
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + ada, null); // was MEMBER_EXISTS for ever
        assertThat(ok(HttpMethod.GET, "/api/v1/groups/" + group + "/members", null)).hasSize(2);
    }

    @Test
    @DisplayName("update: name, staff and center edit; activation date, a closed group and an office move with members are refused")
    void update() throws Exception {
        UUID group = group(null);
        UUID center = center();
        UUID head = UUID.fromString("10000000-0000-0000-0000-000000000001");

        JsonNode edited = ok(HttpMethod.PUT, "/api/v1/groups/" + group,
                body("name", "Renamed group", "externalId", "EXT-9", "officeId", MAIN_BRANCH, "centerId", center));
        assertThat(edited.get("name").asText()).isEqualTo("Renamed group");
        assertThat(edited.get("externalId").asText()).isEqualTo("EXT-9");
        assertThat(edited.get("centerId").asText()).isEqualTo(center.toString());
        assertThat(edited.get("status").asText()).isEqualTo("PENDING"); // an edit never changes the state
        assertThat(jdbc.queryForObject("SELECT new_values->>'name' FROM audit_log WHERE entity_type = 'GROUP' "
                + "AND entity_id = ? AND action = 'UPDATED'", String.class, group.toString())).isEqualTo("Renamed group");

        assertThat(error(HttpMethod.PUT, "/api/v1/groups/" + group,
                body("name", "x", "officeId", MAIN_BRANCH, "activationDate", LocalDate.of(2026, 1, 1)), 400))
                .isEqualTo("ACTIVATION_DATE_NOT_EDITABLE");

        UUID ada = customer("Ada", "Obi");
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + ada, null);
        assertThat(error(HttpMethod.PUT, "/api/v1/groups/" + group, body("name", "x", "officeId", head), 409))
                .isEqualTo("GROUP_HAS_MEMBERS");
        ok(HttpMethod.DELETE, "/api/v1/groups/" + group + "/members/" + ada, null);
        assertThat(ok(HttpMethod.PUT, "/api/v1/groups/" + group, body("name", "Moved", "officeId", head))
                .get("officeId").asText()).isEqualTo(head.toString());

        jdbc.update("UPDATE groups SET status = 'CLOSED' WHERE id = ?", group); // nothing closes a group yet
        assertThat(error(HttpMethod.PUT, "/api/v1/groups/" + group, body("name", "x", "officeId", head), 409))
                .isEqualTo("GROUP_CLOSED");
        assertThat(error(HttpMethod.PUT, "/api/v1/groups/" + UUID.randomUUID(),
                body("name", "x", "officeId", head), 404)).isNotBlank();
    }

    @Test
    @DisplayName("update: a TELLER keeps the staff but can't change or clear it (/assignstaff is ADMIN only)")
    void update_staffNeedsAdmin() throws Exception {
        UUID group = group(null);
        JsonNode officer = ok(HttpMethod.POST, "/api/v1/staff",
                body("firstName", "Officer", "lastName", "Ade", "officeId", MAIN_BRANCH)); // was a 500: display_name
        assertThat(officer.get("displayName").asText()).isEqualTo("Officer Ade");
        UUID staff = UUID.fromString(officer.get("id").asText());
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/assignstaff?staffId=" + staff, null); // dev bypass = ADMIN

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "teller", "n/a", List.of(new SimpleGrantedAuthority("ROLE_TELLER"))));
        try {
            assertThat(groupService.updateGroup(group,
                    new GroupRequest("Teller rename", null, MAIN_BRANCH, staff, null, null)).name())
                    .isEqualTo("Teller rename"); // same staff: allowed
            assertThatThrownBy(() -> groupService.updateGroup(group,
                    new GroupRequest("x", null, MAIN_BRANCH, null, null, null)))
                    .isInstanceOf(CbaException.class).hasMessageContaining("Only an administrator");
            assertThatThrownBy(() -> groupService.updateGroup(group,
                    new GroupRequest("x", null, MAIN_BRANCH, UUID.randomUUID(), null, null)))
                    .isInstanceOf(CbaException.class).hasMessageContaining("Only an administrator");
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertThat(jdbc.queryForObject("SELECT staff_id FROM groups WHERE id = ?", UUID.class, group)).isEqualTo(staff);
    }

    @Test
    @DisplayName("activate: a pending group or center becomes active once; again is 409; an unknown center command 400")
    void activate() throws Exception {
        UUID group = group(null);
        assertThat(ok(HttpMethod.GET, "/api/v1/groups/" + group, null).get("status").asText()).isEqualTo("PENDING");
        assertThat(ok(HttpMethod.POST, "/api/v1/groups/" + group + "/activate", null).get("status").asText()).isEqualTo("ACTIVE");
        assertThat(error(HttpMethod.POST, "/api/v1/groups/" + group + "/activate", 409)).isEqualTo("INVALID_GROUP_STATE");

        UUID center = center();
        assertThat(ok(HttpMethod.POST, "/api/v1/centers/" + center + "?command=activate", null).get("status").asText())
                .isEqualTo("ACTIVE");
        assertThat(error(HttpMethod.POST, "/api/v1/centers/" + center + "?command=activate", 409)).isEqualTo("INVALID_CENTER_STATE");
        assertThat(error(HttpMethod.POST, "/api/v1/centers/" + center + "?command=close", 400)).isEqualTo("UNKNOWN_COMMAND");
    }

    @Test
    @DisplayName("centers: their groups (with member counts) and the members of all of them")
    void centers() throws Exception {
        UUID center = center();
        UUID a = group(center, "A group");
        UUID b = group(center, "B group");
        ok(HttpMethod.POST, "/api/v1/groups/" + a + "/members/" + customer("Chidi", "Eze"), null);
        ok(HttpMethod.POST, "/api/v1/groups/" + b + "/members/" + customer("Dayo", "Lawal"), null);
        ok(HttpMethod.POST, "/api/v1/groups/" + b + "/members/" + customer("Efe", "Okon"), null);

        JsonNode groups = ok(HttpMethod.GET, "/api/v1/centers/" + center + "/groups", null);
        assertThat(groups).hasSize(2);
        assertThat(groups.findValuesAsText("memberCount")).containsExactlyInAnyOrder("1", "2");
        JsonNode members = ok(HttpMethod.GET, "/api/v1/centers/" + center + "/members", null);
        assertThat(members.findValuesAsText("customerName")).containsExactly("Chidi Eze", "Dayo Lawal", "Efe Okon");
        assertThat(members.get(0).get("groupId").asText()).isEqualTo(a.toString());
        assertThat(members.get(0).get("groupName").asText()).isNotBlank();

        JsonNode listed = null;
        for (JsonNode c : ok(HttpMethod.GET, "/api/v1/centers", null)) {
            if (c.get("id").asText().equals(center.toString())) listed = c;
        }
        assertThat(listed).isNotNull();
        assertThat(listed.get("groupCount").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("collection sheet: the group's loans only; due = unpaid instalments due by the meeting date, in the loan's currency; no personal data")
    void collectionSheet() throws Exception {
        UUID group = activeGroup();
        UUID ada = customer("Ada", "Collect");
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + ada, null);
        UUID loan = groupLoan(ada, group);
        UUID personal = loan(ada); // not made through the group: collected at the branch, never on the group's sheet
        LocalDate second = jdbc.queryForObject(
                "SELECT due_date FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 2", LocalDate.class, loan);
        BigDecimal dueByMeeting = jdbc.queryForObject("""
                SELECT SUM(total_due - total_paid) FROM loan_repayment_schedule
                WHERE loan_id = ? AND due_date <= ?""", BigDecimal.class, loan, second);
        BigDecimal outstanding = jdbc.queryForObject("SELECT outstanding_balance FROM loans WHERE id = ?", BigDecimal.class, loan);
        assertThat(dueByMeeting).isLessThan(outstanding);

        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/collectionsheets",
                body("groupId", group, "meetingDate", second.toString()));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        // The phone stored is "+234 803 000 0009"; "0803" matched no phone, only the odd random UUID (L.3: a flaky failure).
        assertThat(r.getBody()).doesNotContain("collect@example.com").doesNotContain("803 000 0009").doesNotContain("\"customer\"");
        JsonNode sheet = json.readTree(r.getBody()).get("data");
        assertThat(sheet.get("groupId").asText()).isEqualTo(group.toString());
        assertThat(sheet.get("items")).as("the group loan only, not the personal loan " + personal).hasSize(1);
        JsonNode item = sheet.get("items").get(0);
        assertThat(item.get("customerName").asText()).isEqualTo("Ada Collect");
        assertThat(item.get("loanId").asText()).isEqualTo(loan.toString());
        assertThat(item.get("loanAccountNumber").asText()).isNotBlank();
        assertThat(item.get("currencyCode").asText()).isEqualTo("USD");
        assertThat(item.get("dueAmount").decimalValue()).isEqualByComparingTo(dueByMeeting);
        assertThat(sheet.get("totals")).hasSize(1);
        assertThat(sheet.get("totals").get(0).get("currencyCode").asText()).isEqualTo("USD");
        assertThat(sheet.get("totals").get(0).get("due").decimalValue()).isEqualByComparingTo(dueByMeeting);

        JsonNode sheets = ok(HttpMethod.GET, "/api/v1/groups/" + group + "/collectionsheets", null);
        assertThat(sheets).hasSize(1);
        assertThat(sheets.get(0).get("items").get(0).get("dueAmount").decimalValue()).isEqualByComparingTo(dueByMeeting);
        assertThat(error(HttpMethod.POST, "/api/v1/collectionsheets",
                body("groupId", group, "meetingDate", second.toString()), 400)).isEqualTo("SHEET_EXISTS");
    }

    @Test
    @DisplayName("GLIM: the loans members took through the group, each in its own currency; no personal data")
    void glim() throws Exception {
        UUID group = activeGroup();
        UUID ada = customer("Ada", "Glim");
        UUID bola = customer("Bola", "Glim");
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + ada, null);
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + bola, null);
        UUID adaLoan = groupLoan(ada, group);
        UUID bolaLoan = groupLoan(bola, group);
        loan(ada); // personal: not listed

        ResponseEntity<String> r = send(HttpMethod.GET, "/api/v1/groups/" + group + "/glimaccounts", null);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        assertThat(r.getBody()).doesNotContain("glim@example.com").doesNotContain("\"customer\"").doesNotContain("\"loan\"");
        JsonNode rows = json.readTree(r.getBody()).get("data");
        assertThat(texts(rows, "loanId")).containsExactlyInAnyOrder(adaLoan.toString(), bolaLoan.toString());
        JsonNode row = rows.get(0);
        assertThat(row.get("id").asText()).isEqualTo(row.get("loanId").asText());
        assertThat(row.get("loanAccountNumber").asText()).isNotBlank();
        assertThat(row.get("loanStatus").asText()).isEqualTo("ACTIVE");
        assertThat(row.get("individualAmount").decimalValue()).isEqualByComparingTo("1200");
        assertThat(row.get("currencyCode").asText()).isEqualTo("USD");
        assertThat(texts(rows, "customerName")).containsExactlyInAnyOrder("Ada Glim", "Bola Glim");

        JsonNode loan = ok(HttpMethod.GET, "/api/v1/loans/" + adaLoan, null);
        assertThat(loan.get("groupId").asText()).isEqualTo(group.toString());
        assertThat(loan.get("groupName").asText()).startsWith("IT Group ");
    }

    @Test
    @DisplayName("a loan through a group: the group must be active and the borrower one of its active members")
    void groupLoanApplication() throws Exception {
        UUID pending = group(null);
        UUID active = activeGroup();
        UUID ada = customer("Ada", "Apply");
        ok(HttpMethod.POST, "/api/v1/groups/" + pending + "/members/" + ada, null);
        UUID account = savings(ada);

        assertThat(error(HttpMethod.POST, "/api/v1/loans", application(ada, account, active), 400))
                .isEqualTo("NOT_A_GROUP_MEMBER");
        // New Loan's picker: the groups the customer belongs to
        assertThat(texts(ok(HttpMethod.GET, "/api/v1/groups?customerId=" + ada, null), "id"))
                .containsExactly(pending.toString());
        assertThat(error(HttpMethod.POST, "/api/v1/loans", application(ada, account, pending), 409))
                .isEqualTo("INVALID_GROUP_STATE");
        assertThat(error(HttpMethod.POST, "/api/v1/loans", application(ada, account, UUID.randomUUID()), 404))
                .isEqualTo("GROUP_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM loans WHERE customer_id = ?", Integer.class, ada)).isZero();
    }

    @Test
    @DisplayName("a member whose loan through the group isn't finished can't be removed — applied for or running; once repaid they can")
    void removeMemberWithGroupLoan() throws Exception {
        UUID group = activeGroup();
        UUID ada = customer("Ada", "Remove");
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + ada, null);
        UUID applied = UUID.fromString(ok(HttpMethod.POST, "/api/v1/loans",
                application(ada, savings(ada), group)).get("id").asText());

        assertThat(error(HttpMethod.DELETE, "/api/v1/groups/" + group + "/members/" + ada, 409))
                .as("still only applied for").isEqualTo("MEMBER_HAS_GROUP_LOAN");
        loanService.approveLoan(applied, "it");
        loanService.disburseLoan(applied);
        assertThat(error(HttpMethod.DELETE, "/api/v1/groups/" + group + "/members/" + ada, 409))
                .as("running").isEqualTo("MEMBER_HAS_GROUP_LOAN");
        jdbc.update("UPDATE loans SET status = 'CLOSED_OBLIGATIONS_MET' WHERE id = ?", applied);
        ok(HttpMethod.DELETE, "/api/v1/groups/" + group + "/members/" + ada, null);
    }

    @Test
    @DisplayName("membership is checked again at approval and at disbursement")
    void membershipRecheckedBeforeMoneyMoves() throws Exception {
        UUID group = activeGroup();
        UUID ada = customer("Ada", "Recheck");
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + ada, null);
        UUID loan = UUID.fromString(ok(HttpMethod.POST, "/api/v1/loans",
                application(ada, savings(ada), group)).get("id").asText());

        // Membership ended behind the API's back (the removal itself is refused while the loan is open).
        jdbc.update("UPDATE group_members SET is_active = false WHERE group_id = ? AND customer_id = ?", group, ada);
        assertThatThrownBy(() -> loanService.approveLoan(loan, "it"))
                .isInstanceOf(CbaException.class).hasMessageContaining("not an active member");

        jdbc.update("UPDATE group_members SET is_active = true WHERE group_id = ? AND customer_id = ?", group, ada);
        loanService.approveLoan(loan, "it");
        jdbc.update("UPDATE groups SET status = 'CLOSED' WHERE id = ?", group);
        assertThatThrownBy(() -> loanService.disburseLoan(loan))
                .isInstanceOf(CbaException.class).hasMessageContaining("active group only");
        assertThat(jdbc.queryForObject("SELECT status FROM loans WHERE id = ?", String.class, loan)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("the old GLIM table is gone, and V87 refuses to drop it while it holds a row")
    void glimTableDropped() throws Exception {
        assertThat(jdbc.queryForObject("SELECT to_regclass('public.glim_accounts') IS NULL", Boolean.class)).isTrue();
        String sql = new ClassPathResource("db/migration/V87__group_loans.sql").getContentAsString(StandardCharsets.UTF_8);
        String check = sql.substring(sql.indexOf("DO $$"), sql.indexOf("END $$;") + "END $$;".length());
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.execute("CREATE TABLE public.glim_accounts (id int)");
            jdbc.execute("INSERT INTO public.glim_accounts VALUES (1)");
            jdbc.execute(check);
        })).hasMessageContaining("V87: glim_accounts still has 1 row(s)");
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.execute("CREATE TABLE public.glim_accounts (id int)");
            jdbc.execute(check); // empty: passes
        });
        assertThat(jdbc.queryForObject("SELECT to_regclass('public.glim_accounts') IS NULL", Boolean.class)).isTrue();
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    UUID group(UUID center) throws Exception {
        return group(center, "IT Group " + UUID.randomUUID().toString().substring(0, 6));
    }

    UUID group(UUID center, String name) throws Exception {
        Map<String, Object> b = body("name", name, "officeId", MAIN_BRANCH);
        if (center != null) b.put("centerId", center);
        return UUID.fromString(ok(HttpMethod.POST, "/api/v1/groups", b).get("id").asText());
    }

    UUID activeGroup() throws Exception {
        UUID group = group(null);
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/activate", null);
        return group;
    }

    UUID center() throws Exception {
        return UUID.fromString(ok(HttpMethod.POST, "/api/v1/centers",
                body("name", "IT Center " + UUID.randomUUID().toString().substring(0, 6), "officeId", MAIN_BRANCH))
                .get("id").asText());
    }

    JsonNode listed(UUID group) throws Exception {
        for (JsonNode g : ok(HttpMethod.GET, "/api/v1/groups", null)) {
            if (g.get("id").asText().equals(group.toString())) return g;
        }
        throw new AssertionError("group not listed");
    }

    UUID customer(String first, String last) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, ?, ?, ?, 'DEMO_ENC:+234 803 000 0009', DATE '1990-01-01', 'ACTIVE', 'groups-it')""",
                id, "GRP-" + id.toString().substring(0, 8), "DEMO_ENC:" + first, "DEMO_ENC:" + last,
                "DEMO_ENC:" + last.toLowerCase() + "@example.com");
        return id;
    }

    /** A disbursed USD loan of 1,200 over 12 months, the customer's own (not through a group). */
    UUID loan(UUID customer) {
        UUID loanId = loanService.applyForLoan(new LoanApplicationRequest(
                customer, USD_LOAN_PRODUCT, savings(customer), new BigDecimal("1200.00"), 12, "groups-it")).id();
        loanService.approveLoan(loanId, "it");
        loanService.disburseLoan(loanId);
        return loanId;
    }

    /** The same loan applied for through {@code group} over HTTP, then approved and disbursed. */
    UUID groupLoan(UUID customer, UUID group) throws Exception {
        UUID loanId = UUID.fromString(ok(HttpMethod.POST, "/api/v1/loans",
                application(customer, savings(customer), group)).get("id").asText());
        loanService.approveLoan(loanId, "it");
        loanService.disburseLoan(loanId);
        return loanId;
    }

    static Map<String, Object> application(UUID customer, UUID account, UUID group) {
        return body("customerId", customer, "productId", USD_LOAN_PRODUCT, "linkedAccountId", account,
                "principalAmount", new BigDecimal("1200.00"), "termMonths", 12, "notes", "groups-it", "groupId", group);
    }

    UUID savings(UUID customer) {
        UUID account = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 100.00, 'USD', DATE '2025-01-01', 'groups-it')""",
                account, "GRP-SAV-" + account.toString().substring(0, 6), customer, SAVINGS_PRODUCT);
        return account;
    }

    JsonNode ok(HttpMethod method, String path, Object body) throws Exception {
        ResponseEntity<String> r = send(method, path, body);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(method + " " + path + " " + r.getBody()).isTrue();
        return r.getBody() == null ? null : json.readTree(r.getBody()).get("data");
    }

    String error(HttpMethod method, String path, int status) throws Exception {
        return error(method, path, null, status);
    }

    String error(HttpMethod method, String path, Object body, int status) throws Exception {
        ResponseEntity<String> r = send(method, path, body);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(status);
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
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

    static List<String> texts(JsonNode array, String field) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.get(field).asText()));
        return out;
    }
}
