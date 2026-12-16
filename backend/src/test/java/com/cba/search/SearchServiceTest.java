package com.cba.search;

import com.cba.common.crypto.FieldEncryptor;
import com.cba.common.exception.CbaException;
import com.cba.customer.CustomerNameIndex;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.AdditionalMatchers.and;
import static org.mockito.AdditionalMatchers.not;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("SearchService — unit tests")
class SearchServiceTest {

    static final String CLIENTS = "FROM customers";

    @Mock JdbcTemplate jdbc;
    @Mock FieldEncryptor fieldEncryptor;
    final CustomerNameIndex nameIndex = new CustomerNameIndex("search-test-name-index-key-0123456789", false);
    SearchService searchService;

    private static final UUID ID = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        searchService = new SearchService(jdbc, nameIndex, fieldEncryptor);
    }

    @Nested
    @DisplayName("Query Guard")
    class QueryGuard {

        @Test
        @DisplayName("null query returns empty list without hitting DB")
        void nullQuery_returnsEmpty() {
            assertThat(searchService.search(null, null)).isEmpty();
            verifyNoInteractions(jdbc);
        }

        @Test
        @DisplayName("blank query returns empty list without hitting DB")
        void blankQuery_returnsEmpty() {
            assertThat(searchService.search("   ", null)).isEmpty();
            verifyNoInteractions(jdbc);
        }

        @Test
        @DisplayName("invalid resource throws CbaException")
        void invalidResource_throws() {
            assertThatThrownBy(() -> searchService.search("john", "INVOICES"))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("resource must be one of");
        }

        @Test
        @DisplayName("valid resource string is case-insensitive")
        void resource_caseInsensitive() {
            when(jdbc.query(contains(CLIENTS), any(RowMapper.class), anyString(), anyString()))
                .thenReturn(List.of());
            assertThatCode(() -> searchService.search("test", "clients")).doesNotThrowAnyException();
        }

        @Test
        @DisplayName("% and _ are matched literally, not as wildcards")
        void wildcardsEscaped() {
            when(jdbc.query(anyString(), any(RowMapper.class), anyString())).thenReturn(List.of());
            searchService.search("50%_off", "LOANS");
            verify(jdbc).query(contains("LIKE ? ESCAPE '\\'"), any(RowMapper.class), eq("%50\\%\\_off%"));
        }
    }

    @Nested
    @DisplayName("Clients — customer number or name")
    class Clients {

        @Test
        @DisplayName("a query with words matches the number OR the name index, with the words' hashes")
        void nameCondition() {
            when(jdbc.query(contains(CLIENTS), any(RowMapper.class), anyString(), anyString())).thenReturn(List.of());
            searchService.search("Adebayo oku", "CLIENTS");

            ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<String> tokens = ArgumentCaptor.forClass(String.class);
            verify(jdbc).query(sql.capture(), any(RowMapper.class), eq("%adebayo oku%"), tokens.capture());
            assertThat(sql.getValue()).contains("external_id ILIKE ? ESCAPE '\\'")
                .contains("OR name_index @> string_to_array(?, ',')::varchar[]");
            assertThat(tokens.getValue().split(",")).containsExactly(nameIndex.queryTokens("Adebayo oku"));
            assertThat(tokens.getValue().toLowerCase()).doesNotContain("adebayo");
        }

        @Test
        @DisplayName("a query with no letters or digits matches the number only")
        void punctuationOnly() {
            when(jdbc.query(contains(CLIENTS), any(RowMapper.class), anyString())).thenReturn(List.of());
            searchService.search("%%", "CLIENTS");

            ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
            verify(jdbc).query(sql.capture(), any(RowMapper.class), eq("%\\%\\%%"));
            assertThat(sql.getValue()).doesNotContain("name_index");
        }

        @Test
        @DisplayName("a client hit carries the decrypted name")
        @SuppressWarnings("unchecked")
        void decryptedName() throws Exception {
            when(jdbc.query(contains(CLIENTS), any(RowMapper.class), anyString(), anyString())).thenReturn(List.of());
            searchService.search("ade", "CLIENTS");
            ArgumentCaptor<RowMapper<SearchResult>> mapper = ArgumentCaptor.forClass(RowMapper.class);
            verify(jdbc).query(anyString(), mapper.capture(), anyString(), anyString());

            ResultSet rs = mock(ResultSet.class);
            when(rs.getString("id")).thenReturn(ID.toString());
            when(rs.getString("external_id")).thenReturn("CUST-0001");
            when(rs.getString("status")).thenReturn("ACTIVE");
            when(rs.getString("first_name_encrypted")).thenReturn("c1");
            when(rs.getString("last_name_encrypted")).thenReturn("c2");
            when(fieldEncryptor.decrypt("c1")).thenReturn("Adébáyọ̀");
            when(fieldEncryptor.decrypt("c2")).thenReturn("Ogunleye");

            SearchResult hit = mapper.getValue().mapRow(rs, 0);
            assertThat(hit).isEqualTo(new SearchResult(ID, "CLIENT", "Adébáyọ̀ Ogunleye", "CUST-0001", "ACTIVE", "CUST-0001"));
        }
    }

    @Nested
    @DisplayName("Scoped Search")
    class ScopedSearch {

        @Test
        @DisplayName("CLIENTS resource returns client results")
        void clientsResource_returnsClients() {
            SearchResult result = new SearchResult(ID, "CLIENT", "Ada Obi", "EXT-001", "ACTIVE", "EXT-001");
            when(jdbc.query(contains(CLIENTS), any(RowMapper.class), anyString(), anyString()))
                .thenReturn(List.of(result));

            List<SearchResult> results = searchService.search("ext-001", "CLIENTS");
            assertThat(results).hasSize(1);
            assertThat(results.get(0).entityType()).isEqualTo("CLIENT");
        }

        @Test
        @DisplayName("LOANS resource returns loan results")
        void loansResource_returnsLoans() {
            SearchResult result = new SearchResult(ID, "LOAN", null, "LN-001", "ACTIVE", null);
            when(jdbc.query(anyString(), any(RowMapper.class), anyString()))
                .thenReturn(List.of(result));

            List<SearchResult> results = searchService.search("LN-001", "LOANS");
            assertThat(results).hasSize(1);
            assertThat(results.get(0).entityType()).isEqualTo("LOAN");
        }

        @Test
        @DisplayName("SAVINGS resource returns account results")
        void savingsResource_returnsAccounts() {
            SearchResult result = new SearchResult(ID, "SAVINGS", "SAVINGS", "ACC-001", "ACTIVE", null);
            when(jdbc.query(anyString(), any(RowMapper.class), anyString()))
                .thenReturn(List.of(result));

            List<SearchResult> results = searchService.search("ACC", "SAVINGS");
            assertThat(results).hasSize(1);
            assertThat(results.get(0).entityType()).isEqualTo("SAVINGS");
        }

        @Test
        @DisplayName("GROUPS resource passes like param twice (name OR external_id)")
        void groupsResource_returnsGroups() {
            SearchResult result = new SearchResult(ID, "GROUP", "Test Group", "GRP-001", "ACTIVE", "GRP-001");
            when(jdbc.query(anyString(), any(RowMapper.class), anyString(), anyString()))
                .thenReturn(List.of(result));

            List<SearchResult> results = searchService.search("test", "GROUPS");
            assertThat(results).hasSize(1);
            assertThat(results.get(0).entityType()).isEqualTo("GROUP");
        }
    }

    @Nested
    @DisplayName("All-Resource Search")
    class AllResourceSearch {

        @Test
        @DisplayName("null resource searches all four entities and aggregates")
        void nullResource_searchesAll() {
            SearchResult client = new SearchResult(ID, "CLIENT", "Ada Obi", "EXT-001", "ACTIVE", "EXT-001");
            SearchResult loanOrAccount = new SearchResult(UUID.randomUUID(), "LOAN", null, "LN-001", "ACTIVE", null);
            SearchResult group = new SearchResult(UUID.randomUUID(), "GROUP", "Test", "GRP-001", "ACTIVE", "GRP-001");

            when(jdbc.query(contains(CLIENTS), any(RowMapper.class), anyString(), anyString()))
                .thenReturn(List.of(client));
            when(jdbc.query(and(not(contains(CLIENTS)), anyString()), any(RowMapper.class), anyString()))
                .thenReturn(List.of(loanOrAccount));
            when(jdbc.query(contains("FROM groups"), any(RowMapper.class), anyString(), anyString()))
                .thenReturn(List.of(group));

            List<SearchResult> results = searchService.search("test", null);
            // client (number or name) + loans + savings + groups
            assertThat(results).hasSize(4);
        }

        @Test
        @DisplayName("blank resource string searches all four entities")
        void blankResource_searchesAll() {
            when(jdbc.query(anyString(), any(RowMapper.class), anyString()))
                .thenReturn(List.of());
            when(jdbc.query(anyString(), any(RowMapper.class), anyString(), anyString()))
                .thenReturn(List.of());

            List<SearchResult> results = searchService.search("xyz", "  ");
            assertThat(results).isEmpty();
        }
    }
}
