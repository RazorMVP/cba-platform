package com.cba.teller;


import com.cba.common.time.BankTime;
import com.cba.common.reference.ReferenceKind;
import com.cba.common.reference.ReferenceNumbers;
import com.cba.account.*;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.teller.dto.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("TellerService — unit tests")
class TellerServiceTest {

    @Mock TellerRepository tellerRepository;
    @Mock CashierRepository cashierRepository;
    @Mock TellerSessionRepository sessionRepository;
    @Mock CashTransactionRepository cashTransactionRepository;
    @Mock AccountRepository accountRepository;
    @Mock com.cba.account.AccountService accountService;
    @Mock com.cba.account.AccountGlPosting accountGlPosting;
    @Mock AuditLogService auditLogService;
    /** T.2: who may use a till — its own tests are TillOwnershipIT; here every caller is allowed. */
    @Mock TillOperator tillOperator;
    @Mock com.cba.office.StaffRepository staffRepository;

    /** Answers kind.format(42), e.g. CUST-000042 (2.1: references come from database sequences). */
    @Mock(strictness = Mock.Strictness.LENIENT) ReferenceNumbers referenceNumbers;
    @InjectMocks TellerService tellerService;

    /** The bank's currency, as FunctionalCurrency.resolve: the request's code, else the record's, else NGN. */
    @Mock com.cba.accounting.FunctionalCurrency functionalCurrency;

    @org.junit.jupiter.api.BeforeEach
    void bankCurrencyIsNaira() {
        lenient().when(functionalCurrency.resolve(any(), any())).thenAnswer(inv -> {
            String requested = inv.getArgument(0);
            String current = inv.getArgument(1);
            if (requested != null && !requested.isBlank()) {
                return com.cba.common.money.CurrencyCodes.require(requested, "currencyCode");
            }
            return current != null ? current : "NGN";
        });
    }


    private UUID tellerId;
    private UUID cashierId;
    private UUID sessionId;
    private Teller teller;
    private Cashier cashier;
    private TellerSession session;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.when(referenceNumbers.next(org.mockito.ArgumentMatchers.any(ReferenceKind.class)))
                .thenAnswer(i -> i.<ReferenceKind>getArgument(0).format(42));
        tellerId  = UUID.randomUUID();
        cashierId = UUID.randomUUID();
        sessionId = UUID.randomUUID();

        teller = new Teller();
        teller.setId(tellerId);
        teller.setName("Main Teller");
        teller.setBranchCode("001");
        teller.setStatus(TellerStatus.ACTIVE);

        cashier = new Cashier();
        cashier.setId(cashierId);
        cashier.setTeller(teller);
        cashier.setStaffId("STAFF-001");

        session = new TellerSession();
        session.setId(sessionId);
        session.setTeller(teller);
        session.setCashier(cashier);
        session.setOpeningBalance(new BigDecimal("1000.00"));
        session.setCurrencyCode("USD");
        session.setStatus(SessionStatus.OPEN);
    }

    // ── Teller CRUD ───────────────────────────────────────────────────

    @Nested
    @DisplayName("getAllTellers")
    class GetAllTellers {

        @Test
        @DisplayName("returns all tellers")
        void getAllTellers_returnsList() {
            when(tellerRepository.findAll()).thenReturn(List.of(teller));
            assertThat(tellerService.getAllTellers()).hasSize(1);
        }
    }

    @Nested
    @DisplayName("getTeller")
    class GetTeller {

        @Test
        @DisplayName("returns teller when found")
        void getTeller_found() {
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));
            assertThat(tellerService.getTeller(tellerId)).isNotNull();
        }

        @Test
        @DisplayName("throws 404 when not found")
        void getTeller_notFound() {
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> tellerService.getTeller(tellerId))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("not found");
        }
    }

    @Nested
    @DisplayName("createTeller")
    class CreateTeller {

        @Test
        @DisplayName("creates and audits teller")
        void createTeller_valid() {
            TellerRequest req = new TellerRequest("Main Teller", "Desc", "001", null,
                    BankTime.today(), null);
            when(tellerRepository.save(any())).thenReturn(teller);

            var resp = tellerService.createTeller(req);
            assertThat(resp).isNotNull();
            verify(auditLogService).log(eq("Teller"), any(), eq("CREATE"), isNull(), any(AuditValues.class));
        }
    }

    @Nested
    @DisplayName("activateTeller")
    class ActivateTeller {

        @Test
        @DisplayName("sets status ACTIVE")
        void activateTeller_succeeds() {
            teller.setStatus(TellerStatus.INACTIVE);
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));
            when(tellerRepository.save(any())).thenReturn(teller);

            tellerService.activateTeller(tellerId);
            assertThat(teller.getStatus()).isEqualTo(TellerStatus.ACTIVE);
            verify(auditLogService).log(eq("Teller"), any(), eq("ACTIVATE"), isNull(), any(AuditValues.class));
        }

        @Test
        @DisplayName("throws when not found")
        void activateTeller_notFound() {
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> tellerService.activateTeller(tellerId))
                .isInstanceOf(CbaException.class);
        }
    }

    @Nested
    @DisplayName("closeTeller")
    class CloseTeller {

        @Test
        @DisplayName("sets status CLOSED and records end date")
        void closeTeller_succeeds() {
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));
            when(tellerRepository.save(any())).thenReturn(teller);

            tellerService.closeTeller(tellerId);
            assertThat(teller.getStatus()).isEqualTo(TellerStatus.CLOSED);
            assertThat(teller.getEndDate()).isNotNull();
        }
    }

    // ── Cashier management ────────────────────────────────────────────

    @Nested
    @DisplayName("assignCashier")
    class AssignCashier {

        @Test
        @DisplayName("assigns cashier to active teller")
        void assignCashier_happyPath() {
            UUID staffId = UUID.randomUUID();
            com.cba.office.Staff staff = new com.cba.office.Staff();
            staff.setId(staffId);
            staff.setDisplayName("Ada Cashier");
            CashierRequest req = new CashierRequest(staffId.toString(), "Main cashier",
                    null, null, true, null, null);
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            when(cashierRepository.save(any())).thenAnswer(inv -> {
                Cashier c = inv.getArgument(0);
                c.setId(cashierId);
                return c;
            });

            var resp = tellerService.assignCashier(tellerId, req);
            assertThat(resp.staffId()).isEqualTo(staffId.toString());
            assertThat(resp.staffName()).isEqualTo("Ada Cashier");
        }

        @Test
        @DisplayName("a cashier must be a staff record (T.2): free text and inactive staff are refused")
        void assignCashier_staffMustExistAndBeActive() {
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));
            assertThatThrownBy(() -> tellerService.assignCashier(tellerId,
                    new CashierRequest("STF-0042", null, null, null, true, null, null)))
                .isInstanceOf(CbaException.class).hasMessageContaining("staff record");

            UUID staffId = UUID.randomUUID();
            com.cba.office.Staff staff = new com.cba.office.Staff();
            staff.setId(staffId);
            staff.setActive(false);
            when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
            assertThatThrownBy(() -> tellerService.assignCashier(tellerId,
                    new CashierRequest(staffId.toString(), null, null, null, true, null, null)))
                .isInstanceOf(CbaException.class).hasMessageContaining("not active");
            verify(cashierRepository, never()).save(any());
        }

        @Test
        @DisplayName("throws when teller is not ACTIVE")
        void assignCashier_tellerNotActive_throws() {
            teller.setStatus(TellerStatus.INACTIVE);
            CashierRequest req = new CashierRequest("STAFF-001", null,
                    null, null, true, null, null);
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));

            assertThatThrownBy(() -> tellerService.assignCashier(tellerId, req))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("not active");
        }
    }

    @Nested
    @DisplayName("getCashiers")
    class GetCashiers {

        @Test
        @DisplayName("returns cashiers for teller")
        void getCashiers_returnsList() {
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));
            when(cashierRepository.findByTellerId(tellerId)).thenReturn(List.of(cashier));

            assertThat(tellerService.getCashiers(tellerId)).hasSize(1);
        }
    }

    // ── Session lifecycle ─────────────────────────────────────────────

    @Nested
    @DisplayName("openSession")
    class OpenSession {

        @Test
        @DisplayName("opens session for active teller and cashier")
        void openSession_happyPath() {
            OpenSessionRequest req = new OpenSessionRequest(new BigDecimal("500.00"), "USD");
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));
            when(cashierRepository.findById(cashierId)).thenReturn(Optional.of(cashier));
            when(sessionRepository.findByCashierIdAndSessionDate(eq(cashierId), any()))
                .thenReturn(Optional.empty());
            when(sessionRepository.save(any())).thenReturn(session);

            var resp = tellerService.openSession(tellerId, cashierId, req);
            assertThat(resp).isNotNull();
            verify(auditLogService).log(eq("TellerSession"), any(), eq("OPEN"), isNull(), any(AuditValues.class));
        }

        @Test
        @DisplayName("throws when cashier belongs to different teller")
        void openSession_cashierMismatch_throws() {
            Teller otherTeller = new Teller();
            otherTeller.setId(UUID.randomUUID());
            cashier.setTeller(otherTeller);

            OpenSessionRequest req = new OpenSessionRequest(BigDecimal.ZERO, "USD");
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));
            when(cashierRepository.findById(cashierId)).thenReturn(Optional.of(cashier));

            assertThatThrownBy(() -> tellerService.openSession(tellerId, cashierId, req))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("does not belong");
        }

        @Test
        @DisplayName("throws when teller is not ACTIVE")
        void openSession_tellerNotActive_throws() {
            teller.setStatus(TellerStatus.INACTIVE);
            OpenSessionRequest req = new OpenSessionRequest(BigDecimal.ZERO, "USD");
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));
            when(cashierRepository.findById(cashierId)).thenReturn(Optional.of(cashier));

            assertThatThrownBy(() -> tellerService.openSession(tellerId, cashierId, req))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("must be ACTIVE");
        }

        @Test
        @DisplayName("throws when session already open for today")
        void openSession_duplicateSession_throws() {
            OpenSessionRequest req = new OpenSessionRequest(BigDecimal.ZERO, "USD");
            when(tellerRepository.findById(tellerId)).thenReturn(Optional.of(teller));
            when(cashierRepository.findById(cashierId)).thenReturn(Optional.of(cashier));
            when(sessionRepository.findByCashierIdAndSessionDate(eq(cashierId), any()))
                .thenReturn(Optional.of(session));

            assertThatThrownBy(() -> tellerService.openSession(tellerId, cashierId, req))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("already has an open session");
        }
    }

    @Nested
    @DisplayName("closeSession")
    class CloseSession {

        @Test
        @DisplayName("calculates closing balance and difference")
        void closeSession_happyPath() {
            CloseSessionRequest req = new CloseSessionRequest(new BigDecimal("1200.00"), "All good");
            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
            when(cashTransactionRepository.sumBySessionIdAndType(sessionId, CashTransactionType.CASH_IN))
                .thenReturn(new BigDecimal("300.00"));
            when(cashTransactionRepository.sumBySessionIdAndType(sessionId, CashTransactionType.CASH_OUT))
                .thenReturn(new BigDecimal("100.00"));
            when(sessionRepository.save(any())).thenReturn(session);

            var resp = tellerService.closeSession(sessionId, req);
            assertThat(resp).isNotNull();
            // openingBalance(1000) + cashIn(300) - cashOut(100) = 1200 expected
            assertThat(session.getClosingBalance()).isEqualByComparingTo("1200.00");
            assertThat(session.getDifference()).isEqualByComparingTo("0.00");
            assertThat(session.getStatus()).isEqualTo(SessionStatus.CLOSED);
            verifyNoInteractions(accountGlPosting); // nothing over or short, nothing to post
        }

        @Test
        @DisplayName("posts a shortage to Cash Over and Short so Cash at Teller matches the count")
        void closeSession_short_postsDifference() {
            CloseSessionRequest req = new CloseSessionRequest(new BigDecimal("1190.00"), "short 10");
            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
            when(cashTransactionRepository.sumBySessionIdAndType(sessionId, CashTransactionType.CASH_IN))
                .thenReturn(new BigDecimal("300.00"));
            when(cashTransactionRepository.sumBySessionIdAndType(sessionId, CashTransactionType.CASH_OUT))
                .thenReturn(new BigDecimal("100.00"));
            when(sessionRepository.save(any())).thenReturn(session);

            tellerService.closeSession(sessionId, req);

            verify(accountGlPosting).postCashCountDifference(
                argThat(d -> d.compareTo(new BigDecimal("-10.00")) == 0), eq("USD"), any(), any(), eq(sessionId));
        }

        @Test
        @DisplayName("throws when session is already CLOSED")
        void closeSession_alreadyClosed_throws() {
            session.setStatus(SessionStatus.CLOSED);
            CloseSessionRequest req = new CloseSessionRequest(BigDecimal.ZERO, null);
            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));

            assertThatThrownBy(() -> tellerService.closeSession(sessionId, req))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("already closed");
        }
    }

    // ── Cash transactions ─────────────────────────────────────────────

    @Nested
    @DisplayName("recordCashTransaction")
    class RecordCashTransaction {

        @Test
        @DisplayName("rejects cash with no account: there is no GL account to post it against")
        void recordCashTransaction_cashIn_noAccount() {
            CashTransactionRequest req = new CashTransactionRequest(
                CashTransactionType.CASH_IN, new BigDecimal("200.00"), "USD", null, "deposit"
            );
            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));

            assertThatThrownBy(() -> tellerService.recordCashTransaction(sessionId, req))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("customer account");
            verifyNoInteractions(accountService);
            verify(cashTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("cash-in goes through AccountService.deposit (lock, GL journal)")
        void recordCashTransaction_cashIn_withAccount() {
            UUID accountId = UUID.randomUUID();
            Account account = buildActiveAccount(accountId, new BigDecimal("500.00"));

            CashTransactionRequest req = new CashTransactionRequest(
                CashTransactionType.CASH_IN, new BigDecimal("200.00"), "USD", accountId, "teller deposit"
            );
            CashTransaction ct = buildCashTx(CashTransactionType.CASH_IN, new BigDecimal("200.00"));

            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));
            when(cashTransactionRepository.save(any())).thenReturn(ct);

            var resp = tellerService.recordCashTransaction(sessionId, req);
            assertThat(resp).isNotNull();
            verify(tillOperator).requireCashier(session);
            verify(accountService).deposit(eq(accountId), argThat(a -> a.compareTo(new BigDecimal("200.00")) == 0),
                any(), eq("teller"));
            verify(accountService, never()).withdraw(any(), any(), any(), any());
        }

        @Test
        @DisplayName("cash-out goes through AccountService.withdraw (holds, floor, GL journal)")
        void recordCashTransaction_cashOut_withAccount() {
            UUID accountId = UUID.randomUUID();
            Account account = buildActiveAccount(accountId, new BigDecimal("500.00"));

            CashTransactionRequest req = new CashTransactionRequest(
                CashTransactionType.CASH_OUT, new BigDecimal("100.00"), "USD", accountId, "withdrawal"
            );
            CashTransaction ct = buildCashTx(CashTransactionType.CASH_OUT, new BigDecimal("100.00"));

            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));
            when(cashTransactionRepository.save(any())).thenReturn(ct);

            tellerService.recordCashTransaction(sessionId, req);
            verify(accountService).withdraw(eq(accountId), argThat(a -> a.compareTo(new BigDecimal("100.00")) == 0),
                any(), eq("teller"));
        }

        @Test
        @DisplayName("rejects cash in a currency other than the till's and the account's")
        void recordCashTransaction_currencyMismatch_throws() {
            UUID accountId = UUID.randomUUID();
            Account account = buildActiveAccount(accountId, new BigDecimal("500.00"));
            CashTransactionRequest req = new CashTransactionRequest(
                CashTransactionType.CASH_IN, new BigDecimal("100.00"), "KES", accountId, null
            );
            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));

            assertThatThrownBy(() -> tellerService.recordCashTransaction(sessionId, req))
                .isInstanceOf(CbaException.class).hasMessageContaining("KES");
            verifyNoInteractions(accountService);
            verify(cashTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("throws when session is closed")
        void recordCashTransaction_sessionClosed_throws() {
            session.setStatus(SessionStatus.CLOSED);
            CashTransactionRequest req = new CashTransactionRequest(
                CashTransactionType.CASH_IN, BigDecimal.TEN, "USD", null, null
            );
            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));

            assertThatThrownBy(() -> tellerService.recordCashTransaction(sessionId, req))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("closed");
        }

        @Test
        @DisplayName("an AccountService rejection (insufficient funds) records no cash movement")
        void recordCashTransaction_insufficientFunds_throws() {
            UUID accountId = UUID.randomUUID();
            Account account = buildActiveAccount(accountId, new BigDecimal("50.00"));

            CashTransactionRequest req = new CashTransactionRequest(
                CashTransactionType.CASH_OUT, new BigDecimal("200.00"), "USD", accountId, "test"
            );

            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));
            when(accountService.withdraw(any(), any(), any(), any()))
                .thenThrow(CbaException.badRequest("BELOW_MINIMUM_BALANCE", "Insufficient available balance"));

            assertThatThrownBy(() -> tellerService.recordCashTransaction(sessionId, req))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("Insufficient");
            verify(cashTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("throws when account is not ACTIVE")
        void recordCashTransaction_accountNotActive_throws() {
            UUID accountId = UUID.randomUUID();
            Account account = buildActiveAccount(accountId, new BigDecimal("500.00"));
            account.setStatus(AccountStatus.FROZEN);

            CashTransactionRequest req = new CashTransactionRequest(
                CashTransactionType.CASH_IN, new BigDecimal("100.00"), "USD", accountId, null
            );

            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));

            assertThatThrownBy(() -> tellerService.recordCashTransaction(sessionId, req))
                .isInstanceOf(CbaException.class);
        }
    }

    @Nested
    @DisplayName("getSessionTransactions")
    class GetSessionTransactions {

        @Test
        @DisplayName("returns transactions for session")
        void getSessionTransactions_returnsList() {
            when(sessionRepository.findById(sessionId)).thenReturn(Optional.of(session));
            when(cashTransactionRepository.findBySessionId(sessionId)).thenReturn(List.of());

            assertThat(tellerService.getSessionTransactions(sessionId)).isEmpty();
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────

    private Account buildActiveAccount(UUID id, BigDecimal balance) {
        com.cba.product.DepositProduct product = new com.cba.product.DepositProduct();
        product.setId(UUID.randomUUID());
        product.setName("Savings");
        product.setShortName("SAVI");
        product.setMinimumBalance(BigDecimal.ZERO);
        product.setAllowOverdraft(false);

        Account a = new Account();
        a.setId(id);
        a.setAccountNumber("001-SAV-0001234");
        a.setProduct(product);
        a.setAccountType(AccountType.SAVINGS);
        a.setStatus(AccountStatus.ACTIVE);
        a.setBalance(balance);
        a.setCurrencyCode("USD");
        return a;
    }

    private CashTransaction buildCashTx(CashTransactionType type, BigDecimal amount) {
        CashTransaction ct = new CashTransaction();
        ct.setId(UUID.randomUUID());
        ct.setSession(session);
        ct.setTeller(teller);
        ct.setCashier(cashier);
        ct.setTransactionType(type);
        ct.setAmount(amount);
        ct.setCurrencyCode("USD");
        return ct;
    }
}
