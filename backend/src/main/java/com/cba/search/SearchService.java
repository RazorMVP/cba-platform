package com.cba.search;

import com.cba.common.crypto.FieldEncryptor;
import com.cba.common.persistence.LikePattern;
import com.cba.customer.CustomerNameIndex;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Locale;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Cross-entity search using JDBC to avoid coupling to every domain module.
 * Mirrors Mifos /search behaviour: searches clients, groups, loans, savings.
 *
 * <p>The query is matched as text ({@code %} and {@code _} are literal, not wildcards). Clients match
 * on the customer number or on their name through the blind index ({@link CustomerNameIndex}): names
 * are encrypted, so the typed words are hashed and compared with the stored hashes, every word must
 * match. A client hit carries the decrypted name.
 */
@Service
@RequiredArgsConstructor
public class SearchService {

    private static final Set<String> ALLOWED_RESOURCES =
        Set.of("CLIENTS", "GROUPS", "LOANS", "SAVINGS");

    private final JdbcTemplate jdbc;
    private final CustomerNameIndex nameIndex;
    private final FieldEncryptor fieldEncryptor;

    @Transactional(readOnly = true)
    public List<SearchResult> search(String query, String resource) {
        if (query == null || query.isBlank()) return List.of();
        if (resource != null && !resource.isBlank() && !ALLOWED_RESOURCES.contains(resource.toUpperCase(Locale.ROOT))) {
            throw new com.cba.common.exception.CbaException("INVALID_RESOURCE",
                "resource must be one of: " + ALLOWED_RESOURCES, org.springframework.http.HttpStatus.BAD_REQUEST);
        }
        String like = LikePattern.containsLower(query);
        List<SearchResult> results = new ArrayList<>();

        boolean all = resource == null || resource.isBlank();

        if (all || "CLIENTS".equalsIgnoreCase(resource)) {
            results.addAll(searchClients(like, query));
        }
        if (all || "LOANS".equalsIgnoreCase(resource)) {
            results.addAll(searchLoans(like));
        }
        if (all || "SAVINGS".equalsIgnoreCase(resource)) {
            results.addAll(searchAccounts(like));
        }
        if (all || "GROUPS".equalsIgnoreCase(resource)) {
            results.addAll(searchGroups(like));
        }
        return results;
    }

    private List<SearchResult> searchClients(String like, String query) {
        String[] tokens = nameIndex.queryTokens(query);
        String sql = """
            SELECT id, 'CLIENT' AS entity_type, external_id, kyc_status AS status,
                   first_name_encrypted, last_name_encrypted
            FROM customers
            WHERE external_id ILIKE ? ESCAPE '\\'
            """ + (tokens.length > 0 ? "   OR name_index @> string_to_array(?, ',')::varchar[]\n" : "") + """
            ORDER BY external_id
            LIMIT 20
            """;
        Object[] args = tokens.length > 0 ? new Object[] {like, String.join(",", tokens)} : new Object[] {like};
        return jdbc.query(sql, (rs, i) -> new SearchResult(
            UUID.fromString(rs.getString("id")),
            "CLIENT",
            name(rs.getString("first_name_encrypted"), rs.getString("last_name_encrypted")),
            rs.getString("external_id"),
            rs.getString("status"),
            rs.getString("external_id")
        ), args);
    }

    private String name(String firstEncrypted, String lastEncrypted) {
        String first = fieldEncryptor.decrypt(firstEncrypted);
        String last = fieldEncryptor.decrypt(lastEncrypted);
        return ((first == null ? "" : first) + " " + (last == null ? "" : last)).strip();
    }

    private List<SearchResult> searchLoans(String like) {
        String sql = """
            SELECT id, 'LOAN' AS entity_type,
                   loan_account_number, status
            FROM loans
            WHERE LOWER(loan_account_number) LIKE ? ESCAPE '\\'
            LIMIT 20
            """;
        return jdbc.query(sql, (rs, i) -> new SearchResult(
            UUID.fromString(rs.getString("id")),
            "LOAN",
            null,
            rs.getString("loan_account_number"),
            rs.getString("status"),
            null
        ), like);
    }

    private List<SearchResult> searchAccounts(String like) {
        String sql = """
            SELECT id, 'SAVINGS' AS entity_type,
                   account_number, account_type, status
            FROM accounts
            WHERE LOWER(account_number) LIKE ? ESCAPE '\\'
            LIMIT 20
            """;
        return jdbc.query(sql, (rs, i) -> new SearchResult(
            UUID.fromString(rs.getString("id")),
            "SAVINGS",
            rs.getString("account_type"),
            rs.getString("account_number"),
            rs.getString("status"),
            null
        ), like);
    }

    private List<SearchResult> searchGroups(String like) {
        String sql = """
            SELECT id, 'GROUP' AS entity_type,
                   name, external_id, status
            FROM groups
            WHERE LOWER(name) LIKE ? ESCAPE '\\'
               OR LOWER(external_id) LIKE ? ESCAPE '\\'
            LIMIT 20
            """;
        return jdbc.query(sql, (rs, i) -> new SearchResult(
            UUID.fromString(rs.getString("id")),
            "GROUP",
            rs.getString("name"),
            rs.getString("external_id"),
            rs.getString("status"),
            rs.getString("external_id")
        ), like, like);
    }
}
