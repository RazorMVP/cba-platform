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
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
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
    @DisplayName("collection sheet: due = unpaid instalments due by the meeting date, in the loan's currency; no personal data")
    void collectionSheet() throws Exception {
        UUID group = group(null);
        UUID ada = customer("Ada", "Collect");
        ok(HttpMethod.POST, "/api/v1/groups/" + group + "/members/" + ada, null);
        UUID loan = loan(ada);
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
        assertThat(r.getBody()).doesNotContain("collect@example.com").doesNotContain("0803").doesNotContain("\"customer\"");
        JsonNode sheet = json.readTree(r.getBody()).get("data");
        assertThat(sheet.get("groupId").asText()).isEqualTo(group.toString());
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
    @DisplayName("GLIM: each member's share of the group loan, in its currency; no personal data")
    void glim() throws Exception {
        UUID group = group(null);
        UUID ada = customer("Ada", "Glim");
        UUID loan = loan(ada);
        jdbc.update("""
                INSERT INTO glim_accounts (group_id, loan_id, customer_id, principal_share, outstanding_share,
                                           individual_amount, currency_code)
                VALUES (?, ?, ?, 600, 600, 600, 'USD')""", group, loan, ada);
        ResponseEntity<String> r = send(HttpMethod.GET, "/api/v1/groups/" + group + "/glimaccounts", null);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        assertThat(r.getBody()).doesNotContain("glim@example.com").doesNotContain("\"customer\"").doesNotContain("\"loan\"");
        JsonNode row = json.readTree(r.getBody()).get("data").get(0);
        assertThat(row.get("customerName").asText()).isEqualTo("Ada Glim");
        assertThat(row.get("loanId").asText()).isEqualTo(loan.toString());
        assertThat(row.get("loanAccountNumber").asText()).isNotBlank();
        assertThat(row.get("individualAmount").decimalValue()).isEqualByComparingTo("600");
        assertThat(row.get("currencyCode").asText()).isEqualTo("USD");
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

    /** A disbursed USD loan of 1,200 over 12 months. */
    UUID loan(UUID customer) {
        UUID account = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 100.00, 'USD', DATE '2025-01-01', 'groups-it')""",
                account, "GRP-SAV-" + account.toString().substring(0, 6), customer, SAVINGS_PRODUCT);
        UUID loanId = loanService.applyForLoan(new LoanApplicationRequest(
                customer, USD_LOAN_PRODUCT, account, new BigDecimal("1200.00"), 12, "groups-it")).id();
        loanService.approveLoan(loanId, "it");
        loanService.disburseLoan(loanId);
        return loanId;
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

    @SuppressWarnings("unused")
    static List<String> texts(JsonNode array, String field) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.get(field).asText()));
        return out;
    }
}
