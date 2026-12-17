package com.cba.social;

import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("MakerCheckerService — the maker and checker are the signed-in users, never the same one")
class MakerCheckerServiceTest {

    @Mock MakerCheckerRepository makerCheckerRepository;
    @Mock AuditLogService auditLogService;

    private String signedIn;
    private MakerCheckerService service;
    private UUID entryId;
    private MakerChecker entry;

    @BeforeEach
    void setUp() {
        signedIn = "checker.ade";
        service = new MakerCheckerService(makerCheckerRepository, auditLogService,
                () -> Optional.ofNullable(signedIn), new ObjectMapper());
        entryId = UUID.randomUUID();
        entry = new MakerChecker();
        entry.setId(entryId);
        entry.setActionName("CREATE_LOAN");
        entry.setEntityName("Loan");
        entry.setCommandAsJson("{\"amount\":5000}");
        entry.setStatus(MakerChecker.Status.PENDING);
        entry.setMadeBy("maker.bola");
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private void signedInWithRole(String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(signedIn, null, "ROLE_" + role));
    }

    @Nested
    @DisplayName("Read")
    class Read {

        @Test
        @DisplayName("list filters by status, newest first")
        void listByStatus() {
            when(makerCheckerRepository.findByStatus(eq(MakerChecker.Status.APPROVED), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(entry)));

            assertThat(service.list(MakerChecker.Status.APPROVED, PageRequest.of(0, 20)).getContent()).hasSize(1);

            ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
            verify(makerCheckerRepository).findByStatus(eq(MakerChecker.Status.APPROVED), page.capture());
            assertThat(page.getValue().getSort()).isEqualTo(Sort.by(Sort.Direction.DESC, "madeOnDate"));
        }

        @Test
        @DisplayName("list without a status returns every status")
        void listAll() {
            when(makerCheckerRepository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of(entry)));
            assertThat(service.list(null, PageRequest.of(0, 20)).getContent()).hasSize(1);
            verify(makerCheckerRepository, never()).findByStatus(any(), any());
        }

        @Test
        @DisplayName("get throws when not found")
        void getNotFound() {
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.get(entryId)).isInstanceOf(CbaException.class);
        }
    }

    @Nested
    @DisplayName("Create")
    class Create {

        @Test
        @DisplayName("the maker is the signed-in user")
        void makerIsSignedInUser() {
            signedIn = "maker.bola";
            when(makerCheckerRepository.save(any())).thenAnswer(inv -> {
                MakerChecker saved = inv.getArgument(0);
                saved.setId(UUID.randomUUID());
                return saved;
            });

            MakerChecker made = service.create(new MakerCheckerService.CreateMakerCheckerRequest(
                    "CREATE_LOAN", "Loan", UUID.randomUUID(), "{\"amount\":5000}"));

            assertThat(made.getMadeBy()).isEqualTo("maker.bola");
            assertThat(made.getStatus()).isEqualTo(MakerChecker.Status.PENDING);
        }

        @ParameterizedTest(name = "\"{0}\" → 400 INVALID_COMMAND_JSON")
        @ValueSource(strings = {"not json", "[1,2]", "\"text\"", "42", "{\"open\":"})
        @DisplayName("the command must be a JSON object")
        void commandMustBeObject(String json) {
            assertThatThrownBy(() -> service.create(new MakerCheckerService.CreateMakerCheckerRequest(
                    "CREATE_LOAN", "Loan", null, json)))
                .isInstanceOfSatisfying(CbaException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("INVALID_COMMAND_JSON"));
            verify(makerCheckerRepository, never()).save(any());
        }

        @Test
        @DisplayName("no identifiable user → 403, nothing saved")
        void noUser() {
            signedIn = null;
            assertThatThrownBy(() -> service.create(new MakerCheckerService.CreateMakerCheckerRequest(
                    "CREATE_LOAN", "Loan", null, "{}")))
                .isInstanceOfSatisfying(CbaException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("USER_UNIDENTIFIED"));
            verify(makerCheckerRepository, never()).save(any());
        }
    }

    @Nested
    @DisplayName("Approve and reject")
    class ApproveAndReject {

        @Test
        @DisplayName("approve by another user: APPROVED, checkedBy = the signed-in user, audited")
        void approveByAnother() {
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));
            when(makerCheckerRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            MakerChecker result = service.approve(entryId);

            assertThat(result.getStatus()).isEqualTo(MakerChecker.Status.APPROVED);
            assertThat(result.getCheckedBy()).isEqualTo("checker.ade");
            assertThat(result.getCheckedOnDate()).isNotNull();
            ArgumentCaptor<AuditValues> audit = ArgumentCaptor.forClass(AuditValues.class);
            verify(auditLogService).log(eq("MakerChecker"), eq(entryId.toString()), eq("APPROVE"),
                    org.mockito.ArgumentMatchers.<AuditValues>isNull(), audit.capture());
            assertThat(audit.getValue().get("madeBy")).isEqualTo("maker.bola");
            assertThat(audit.getValue().get("checkedBy")).isEqualTo("checker.ade");
        }

        @Test
        @DisplayName("reject by another user: REJECTED")
        void rejectByAnother() {
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));
            when(makerCheckerRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            assertThat(service.reject(entryId).getStatus()).isEqualTo(MakerChecker.Status.REJECTED);
        }

        @Test
        @DisplayName("the maker can't approve their own request: 403 SAME_USER, unchanged")
        void makerCannotApprove() {
            signedIn = "maker.bola";
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));

            assertThatThrownBy(() -> service.approve(entryId))
                .isInstanceOfSatisfying(CbaException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("SAME_USER"));
            assertThat(entry.getStatus()).isEqualTo(MakerChecker.Status.PENDING);
            verify(makerCheckerRepository, never()).save(any());
        }

        @Test
        @DisplayName("the maker can't reject their own request either")
        void makerCannotReject() {
            signedIn = "maker.bola";
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));

            assertThatThrownBy(() -> service.reject(entryId))
                .isInstanceOfSatisfying(CbaException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("SAME_USER"));
        }

        @Test
        @DisplayName("an entry made before V72 (unverified maker) can't be decided: 403 UNVERIFIED_MAKER")
        void unverifiedMaker() {
            entry.setMadeBy("unverified:" + UUID.randomUUID());
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));

            assertThatThrownBy(() -> service.approve(entryId))
                .isInstanceOfSatisfying(CbaException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("UNVERIFIED_MAKER"));
            assertThatThrownBy(() -> service.reject(entryId))
                .isInstanceOfSatisfying(CbaException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("UNVERIFIED_MAKER"));
            verify(makerCheckerRepository, never()).save(any());
        }

        @Test
        @DisplayName("an entry already decided → 400 NOT_PENDING")
        void notPending() {
            entry.setStatus(MakerChecker.Status.APPROVED);
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));

            assertThatThrownBy(() -> service.approve(entryId))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("not in PENDING state");
        }
    }

    @Nested
    @DisplayName("Withdraw")
    class Withdraw {

        @Test
        @DisplayName("the maker can withdraw their own pending request")
        void byMaker() {
            signedIn = "maker.bola";
            signedInWithRole("TELLER");
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));

            service.delete(entryId);
            verify(makerCheckerRepository).delete(entry);
        }

        @Test
        @DisplayName("an administrator can withdraw anyone's pending request")
        void byAdmin() {
            signedInWithRole("ADMIN");
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));

            service.delete(entryId);
            verify(makerCheckerRepository).delete(entry);
        }

        @Test
        @DisplayName("another teller can't: 403 NOT_MAKER")
        void otherTeller() {
            signedInWithRole("TELLER");
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));

            assertThatThrownBy(() -> service.delete(entryId))
                .isInstanceOfSatisfying(CbaException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("NOT_MAKER"));
            verify(makerCheckerRepository, never()).delete(any());
        }

        @Test
        @DisplayName("an administrator can withdraw an entry with an unverified maker")
        void unverifiedByAdmin() {
            entry.setMadeBy("unverified:" + UUID.randomUUID());
            signedInWithRole("ADMIN");
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));

            service.delete(entryId);
            verify(makerCheckerRepository).delete(entry);
        }

        @Test
        @DisplayName("an entry already decided can't be withdrawn")
        void notPending() {
            entry.setStatus(MakerChecker.Status.APPROVED);
            when(makerCheckerRepository.findById(entryId)).thenReturn(Optional.of(entry));

            assertThatThrownBy(() -> service.delete(entryId))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("Only PENDING entries can be deleted");
        }
    }
}
