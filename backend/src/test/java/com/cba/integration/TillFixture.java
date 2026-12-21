package com.cba.integration;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.List;
import java.util.UUID;

/**
 * Tills for integration tests (T.2): a till's cashier is a staff record, and only the user linked to it can put cash
 * through the till. {@link #cashier} makes a staff member and their user; {@link #openTill} opens a session for them;
 * {@link #signIn} acts as a user for service calls (Keycloak {@code sub} + {@code preferred_username}, as in
 * production). Call {@code SecurityContextHolder.clearContext()} after a test that signs in.
 */
final class TillFixture {

    static final UUID DEMO_OFFICE = UUID.fromString("10000000-0000-0000-0000-000000000001");

    private TillFixture() {
    }

    /** A staff member and the user linked to them. */
    record Cashier(UUID staffId, UUID userId, String username, String subject) {
        void signIn(String... roles) {
            TillFixture.signIn(subject, username, roles.length == 0 ? new String[] {"ROLE_TELLER"} : roles);
        }
    }

    static Cashier cashier(JdbcTemplate jdbc, String tag) {
        UUID staff = UUID.randomUUID(), user = UUID.randomUUID();
        String suffix = tag + "-" + staff.toString().substring(0, 8);
        jdbc.update("INSERT INTO staff (id, office_id, first_name, last_name, active) VALUES (?, ?, 'Till', ?, TRUE)",
                staff, DEMO_OFFICE, suffix);
        String username = "till-" + suffix;
        String subject = "kc-" + user;
        jdbc.update("""
                INSERT INTO platform_users (id, username, email, first_name, last_name, keycloak_id, staff_id, enabled)
                VALUES (?, ?, ?, 'Till', ?, ?, ?, TRUE)""",
                user, username, username + "@example.com", suffix, subject, staff);
        return new Cashier(staff, user, username, subject);
    }

    /** An open till today in {@code currency} whose cashier is {@code staffId} (any text, to test pre-T.2 rows). */
    static UUID openTill(JdbcTemplate jdbc, String staffId, String currency) {
        UUID teller = UUID.randomUUID(), cashier = UUID.randomUUID(), session = UUID.randomUUID();
        jdbc.update("INSERT INTO tellers (id, name, branch_code, status) VALUES (?, ?, '001', 'ACTIVE')",
                teller, "IT till " + teller.toString().substring(0, 6));
        jdbc.update("INSERT INTO cashiers (id, teller_id, staff_id) VALUES (?, ?, ?)", cashier, teller, staffId);
        jdbc.update("""
                INSERT INTO teller_sessions (id, teller_id, cashier_id, opening_balance, currency_code, status)
                VALUES (?, ?, ?, 1000.00, ?, 'OPEN')""", session, teller, cashier, currency);
        return session;
    }

    static void signIn(String subject, String username, String... roles) {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject(subject)
                .claim("preferred_username", username).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt,
                List.of(roles).stream().map(SimpleGrantedAuthority::new).toList()));
    }
}
