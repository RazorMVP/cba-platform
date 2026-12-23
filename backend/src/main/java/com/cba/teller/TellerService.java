package com.cba.teller;


import com.cba.common.time.BankTime;
import com.cba.common.reference.ReferenceKind;
import com.cba.common.reference.ReferenceNumbers;
import com.cba.account.Account;
import com.cba.account.AccountGlPosting;
import com.cba.account.AccountRepository;
import com.cba.account.AccountService;
import com.cba.account.AccountStatus;
import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
import com.cba.common.exception.CbaException;
import com.cba.teller.dto.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class TellerService {

    private final TellerRepository tellerRepository;
    private final ReferenceNumbers referenceNumbers;
    private final CashierRepository cashierRepository;
    private final TellerSessionRepository sessionRepository;
    private final CashTransactionRepository cashTransactionRepository;
    private final AccountRepository accountRepository;
    private final AccountService accountService;
    private final AccountGlPosting accountGlPosting;
    private final AuditLogService auditLogService;
    private final com.cba.accounting.FunctionalCurrency functionalCurrency;
    private final TillOperator tillOperator;
    private final com.cba.office.StaffRepository staffRepository;

    // ── Teller CRUD ──────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<TellerResponse> getAllTellers() {
        return tellerRepository.findAll().stream().map(TellerResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public TellerResponse getTeller(UUID id) {
        return TellerResponse.from(findTellerById(id));
    }

    @Transactional
    public TellerResponse createTeller(TellerRequest request) {
        Teller teller = new Teller();
        applyTellerFields(teller, request);
        Teller saved = tellerRepository.save(teller);
        auditLogService.log("Teller", saved.getId().toString(), "CREATE", null, auditOf(saved));
        return TellerResponse.from(saved);
    }

    @Transactional
    public TellerResponse updateTeller(UUID id, TellerRequest request) {
        Teller teller = findTellerById(id);
        applyTellerFields(teller, request);
        Teller saved = tellerRepository.save(teller);
        auditLogService.log("Teller", id.toString(), "UPDATE", null, auditOf(saved));
        return TellerResponse.from(saved);
    }

    @Transactional
    public TellerResponse activateTeller(UUID id) {
        Teller teller = findTellerById(id);
        teller.setStatus(TellerStatus.ACTIVE);
        Teller saved = tellerRepository.save(teller);
        auditLogService.log("Teller", id.toString(), "ACTIVATE", null, auditOf(saved));
        return TellerResponse.from(saved);
    }

    @Transactional
    public TellerResponse closeTeller(UUID id) {
        Teller teller = findTellerById(id);
        teller.setStatus(TellerStatus.CLOSED);
        teller.setEndDate(BankTime.today());
        Teller saved = tellerRepository.save(teller);
        auditLogService.log("Teller", id.toString(), "CLOSE", null, auditOf(saved));
        return TellerResponse.from(saved);
    }

    // ── Cashier management ───────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<CashierResponse> getCashiers(UUID tellerId) {
        findTellerById(tellerId);
        return cashierRepository.findByTellerId(tellerId)
                .stream().map(this::toResponse).toList();
    }

    @Transactional
    public CashierResponse assignCashier(UUID tellerId, CashierRequest request) {
        Teller teller = findTellerById(tellerId);
        if (teller.getStatus() != TellerStatus.ACTIVE) {
            throw CbaException.badRequest("TELLER_NOT_ACTIVE",
                    "Teller " + tellerId + " is not active — cannot assign cashiers");
        }

        // A cashier is a staff record (T.2, D4a): the till check matches the signed-in user to it through
        // platform_users.staff_id, so free text would make the till unusable by anyone.
        UUID staffId = TillOperator.parse(request.staffId());
        com.cba.office.Staff staff = staffId == null ? null : staffRepository.findById(staffId).orElse(null);
        if (staff == null) {
            throw CbaException.badRequest("STAFF_NOT_FOUND", "staffId must be the id of a staff record");
        }
        if (!staff.isActive()) {
            throw CbaException.badRequest("STAFF_INACTIVE", "Staff member " + staffId + " is not active");
        }

        Cashier cashier = new Cashier();
        cashier.setTeller(teller);
        cashier.setStaffId(staffId.toString());
        cashier.setDescription(request.description());
        cashier.setStartDate(request.startDate() != null ? request.startDate() : BankTime.today());
        cashier.setEndDate(request.endDate());
        cashier.setFullDay(request.fullDay());
        cashier.setStartTime(request.startTime());
        cashier.setEndTime(request.endTime());

        Cashier saved = cashierRepository.save(cashier);
        auditLogService.log("Cashier", saved.getId().toString(), "ASSIGN", null, auditOf(saved));
        return CashierResponse.from(saved, staff.getDisplayName());
    }

    // ── Session lifecycle ────────────────────────────────────────────

    @Transactional
    public SessionResponse openSession(UUID tellerId, UUID cashierId, OpenSessionRequest request) {
        Teller teller = findTellerById(tellerId);
        Cashier cashier = findCashierById(cashierId);

        if (!cashier.getTeller().getId().equals(tellerId)) {
            throw CbaException.badRequest("CASHIER_TELLER_MISMATCH",
                    "Cashier " + cashierId + " does not belong to teller " + tellerId);
        }
        if (teller.getStatus() != TellerStatus.ACTIVE) {
            throw CbaException.badRequest("TELLER_NOT_ACTIVE",
                    "Teller " + tellerId + " must be ACTIVE to open a session");
        }

        LocalDate today = BankTime.today();
        if (sessionRepository.findByCashierIdAndSessionDate(cashierId, today).isPresent()) {
            throw CbaException.conflict("SESSION_ALREADY_OPEN",
                    "Cashier " + cashierId + " already has an open session for today");
        }

        TellerSession session = new TellerSession();
        session.setTeller(teller);
        session.setCashier(cashier);
        // The cashier opens their own till, or an ADMIN issues the float (T.2, D2a).
        boolean byCashier = tillOperator.requireCashierOrAdmin(session);
        session.setOpenedBy(tillOperator.actor());
        session.setSessionDate(today);
        session.setOpeningBalance(request.openingBalance());
        session.setCurrencyCode(functionalCurrency.resolve(request.currencyCode(), null));
        session.setStatus(SessionStatus.OPEN);

        TellerSession saved = sessionRepository.save(session);
        auditLogService.log("TellerSession", saved.getId().toString(), "OPEN", null,
                AuditValues.of("openingBalance", request.openingBalance(), "openedBy", saved.getOpenedBy(),
                        "byCashier", byCashier));
        return SessionResponse.from(saved);
    }

    @Transactional
    public SessionResponse closeSession(UUID sessionId, CloseSessionRequest request) {
        TellerSession session = findSessionById(sessionId);
        // The cashier settles their own till, or an ADMIN closes an abandoned one (T.2, D2a).
        boolean byCashier = tillOperator.requireCashierOrAdmin(session);

        if (session.getStatus() != SessionStatus.OPEN) {
            throw CbaException.conflict("SESSION_NOT_OPEN",
                    "Session " + sessionId + " is already closed");
        }

        BigDecimal totalCashIn  = cashTransactionRepository.sumBySessionIdAndType(sessionId, CashTransactionType.CASH_IN);
        BigDecimal totalCashOut = cashTransactionRepository.sumBySessionIdAndType(sessionId, CashTransactionType.CASH_OUT);
        BigDecimal expectedClosing = session.getOpeningBalance().add(totalCashIn).subtract(totalCashOut);

        session.setClosingBalance(expectedClosing);
        session.setActualCash(request.actualCash());
        session.setDifference(request.actualCash().subtract(expectedClosing));
        session.setSettlementNote(request.settlementNote());
        session.setStatus(SessionStatus.CLOSED);
        session.setClosedAt(Instant.now());
        session.setClosedBy(tillOperator.actor());

        TellerSession saved = sessionRepository.save(session);
        // The count is the fact: book the difference so Cash at Teller matches the till.
        if (session.getDifference().signum() != 0) {
            accountGlPosting.postCashCountDifference(session.getDifference(), session.getCurrencyCode(),
                    BankTime.today(), "Teller cash " + (session.getDifference().signum() > 0 ? "over" : "short")
                    + " at session close", sessionId);
        }
        auditLogService.log("TellerSession", sessionId.toString(), "CLOSE",
                null, AuditValues.of("closingBalance", expectedClosing, "difference", session.getDifference(),
                        "closedBy", session.getClosedBy(), "byCashier", byCashier));
        return SessionResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public SessionResponse getSession(UUID sessionId) {
        return SessionResponse.from(findSessionById(sessionId));
    }

    @Transactional(readOnly = true)
    public List<SessionResponse> getSessions(UUID tellerId) {
        findTellerById(tellerId);
        return sessionRepository.findByTellerId(tellerId)
                .stream().map(SessionResponse::from).toList();
    }

    // ── Cash transactions ────────────────────────────────────────────

    @Transactional
    public CashTransactionResponse recordCashTransaction(UUID sessionId, CashTransactionRequest request) {
        TellerSession session = findSessionById(sessionId);
        tillOperator.requireCashier(session);

        if (session.getStatus() != SessionStatus.OPEN) {
            throw CbaException.badRequest("SESSION_NOT_OPEN",
                    "Session " + sessionId + " is closed — cannot record transactions");
        }

        // Cash only enters or leaves the till against a customer account: that account's
        // savings control is the other side of the Cash at Teller journal. With no account
        // there is nothing to post against, and an unposted cash movement is not allowed.
        if (request.accountId() == null) {
            throw CbaException.badRequest("ACCOUNT_REQUIRED",
                    "A teller cash transaction must name the customer account it credits or debits");
        }
        Account account = accountRepository.findById(request.accountId())
                .orElseThrow(() -> CbaException.notFound("Account", request.accountId()));
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw CbaException.badRequest("ACCOUNT_NOT_ACTIVE",
                    "Account " + request.accountId() + " is not active");
        }
        String currency = request.currencyCode() != null
                ? request.currencyCode().toUpperCase(Locale.ROOT) : session.getCurrencyCode();
        if (!currency.equalsIgnoreCase(session.getCurrencyCode())
                || !currency.equalsIgnoreCase(account.getCurrencyCode())) {
            throw CbaException.badRequest("CURRENCY_MISMATCH",
                    "Cash in " + currency + " cannot move through a " + session.getCurrencyCode()
                    + " till into a " + account.getCurrencyCode() + " account");
        }

        // AccountService locks the account, applies holds, floors and lock-in, writes the
        // account transaction and posts the GL journal — the same path as a counter deposit.
        if (request.transactionType() == CashTransactionType.CASH_IN) {
            accountService.deposit(account.getId(), request.amount(), "Teller cash deposit", "teller");
        } else {
            accountService.withdraw(account.getId(), request.amount(), "Teller cash withdrawal", "teller");
        }

        CashTransaction tx = new CashTransaction();
        tx.setSession(session);
        tx.setTeller(session.getTeller());
        tx.setCashier(session.getCashier());
        tx.setAccount(account);
        tx.setTransactionType(request.transactionType());
        tx.setAmount(request.amount());
        tx.setCurrencyCode(currency);
        tx.setDescription(request.description());
        tx.setReferenceNumber(referenceNumbers.next(ReferenceKind.TELLER_CASH));
        tx.setCreatedBy(tillOperator.actor());

        CashTransaction saved = cashTransactionRepository.save(tx);
        auditLogService.log("CashTransaction", saved.getId().toString(), "RECORD", null, auditOf(saved));
        return CashTransactionResponse.from(saved);
    }

    /**
     * Checks a till before cash is put through it in bulk (G1b, a collection sheet): it exists, is open and is the
     * caller's own (T.2) — the same checks {@link #recordLoanCash} makes for each line, done once so a refusal is
     * one answer and not one per line.
     *
     * @return the till's currency
     */
    @Transactional
    public String requireOwnOpenTill(UUID sessionId) {
        TellerSession session = findSessionById(sessionId);
        tillOperator.requireCashier(session);
        if (session.getStatus() != SessionStatus.OPEN) {
            throw CbaException.badRequest("SESSION_NOT_OPEN",
                    "Session " + sessionId + " is closed — cannot record transactions");
        }
        return session.getCurrencyCode();
    }

    /**
     * Records cash entering or leaving an open till for a loan (repayment, foreclosure,
     * charge payment), so the session's expected closing balance includes it. The caller
     * posts the journal, with Cash at Teller on one side, in the same transaction.
     *
     * @return the till record's reference number
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public String recordLoanCash(UUID sessionId, CashTransactionType type, BigDecimal amount,
                                 String currency, UUID loanId, String description) {
        TellerSession session = findSessionById(sessionId);
        tillOperator.requireCashier(session);
        if (session.getStatus() != SessionStatus.OPEN) {
            throw CbaException.badRequest("SESSION_NOT_OPEN",
                    "Session " + sessionId + " is closed — cannot record transactions");
        }
        if (!currency.equalsIgnoreCase(session.getCurrencyCode())) {
            throw CbaException.badRequest("CURRENCY_MISMATCH",
                    "Cash in " + currency + " cannot move through a " + session.getCurrencyCode() + " till");
        }
        CashTransaction tx = new CashTransaction();
        tx.setSession(session);
        tx.setTeller(session.getTeller());
        tx.setCashier(session.getCashier());
        tx.setLoanId(loanId);
        tx.setTransactionType(type);
        tx.setAmount(amount);
        tx.setCurrencyCode(session.getCurrencyCode());
        tx.setDescription(description);
        tx.setReferenceNumber(referenceNumbers.next(ReferenceKind.TELLER_CASH));
        tx.setCreatedBy(tillOperator.actor());
        CashTransaction saved = cashTransactionRepository.save(tx);
        auditLogService.log("CashTransaction", saved.getId().toString(), "RECORD", null,
                AuditValues.of("loanId", loanId, "type", type, "amount", amount));
        return saved.getReferenceNumber();
    }

    /**
     * Records cash taken in at the till to fund a term deposit when it is activated (PR 3a, D5a), so the session's
     * expected closing balance includes it. Like {@link #recordLoanCash}, the caller moves the money and posts the
     * journal (DR Cash at Teller / CR Time Deposits) in the same transaction — the deposit account is still
     * APPROVED at this point, so the counter-deposit path (ACTIVE accounts only) can't be used.
     *
     * @return the till record's reference number
     */
    public String recordTermDepositCash(UUID sessionId, BigDecimal amount, Account account, String description) {
        TellerSession session = findSessionById(sessionId);
        tillOperator.requireCashier(session);
        if (session.getStatus() != SessionStatus.OPEN) {
            throw CbaException.badRequest("SESSION_NOT_OPEN",
                    "Session " + sessionId + " is closed — cannot record transactions");
        }
        if (!account.getCurrencyCode().equalsIgnoreCase(session.getCurrencyCode())) {
            throw CbaException.badRequest("CURRENCY_MISMATCH",
                    "Cash in " + session.getCurrencyCode() + " cannot fund a " + account.getCurrencyCode() + " deposit");
        }
        CashTransaction tx = new CashTransaction();
        tx.setSession(session);
        tx.setTeller(session.getTeller());
        tx.setCashier(session.getCashier());
        tx.setAccount(account);
        tx.setTransactionType(CashTransactionType.CASH_IN);
        tx.setAmount(amount);
        tx.setCurrencyCode(session.getCurrencyCode());
        tx.setDescription(description);
        tx.setReferenceNumber(referenceNumbers.next(ReferenceKind.TELLER_CASH));
        tx.setCreatedBy(tillOperator.actor());
        CashTransaction saved = cashTransactionRepository.save(tx);
        auditLogService.log("CashTransaction", saved.getId().toString(), "RECORD", null, auditOf(saved));
        return saved.getReferenceNumber();
    }

    @Transactional(readOnly = true)
    public List<CashTransactionResponse> getSessionTransactions(UUID sessionId) {
        findSessionById(sessionId);
        return cashTransactionRepository.findBySessionId(sessionId)
                .stream().map(CashTransactionResponse::from).toList();
    }

    // ── Private helpers ──────────────────────────────────────────────

    private CashierResponse toResponse(Cashier c) {
        UUID staffId = TillOperator.parse(c.getStaffId());
        String name = staffId == null ? null
                : staffRepository.findById(staffId).map(com.cba.office.Staff::getDisplayName).orElse(null);
        return CashierResponse.from(c, name);
    }

    private Teller findTellerById(UUID id) {
        return tellerRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("Teller", id));
    }

    private Cashier findCashierById(UUID id) {
        return cashierRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("Cashier", id));
    }

    private TellerSession findSessionById(UUID id) {
        return sessionRepository.findById(id)
                .orElseThrow(() -> CbaException.notFound("TellerSession", id));
    }

    private void applyTellerFields(Teller teller, TellerRequest request) {
        teller.setName(request.name());
        teller.setDescription(request.description());
        teller.setBranchCode(request.branchCode());
        teller.setOfficeId(request.officeId());
        if (request.startDate() != null) teller.setStartDate(request.startDate());
        teller.setEndDate(request.endDate());
    }

    // ── Audit values: facts only, never the entity (audit_log is append-only) ──

    private static AuditValues auditOf(CashTransaction e) {
        return AuditValues.builder()
                .put("sessionId", e.getSession() == null ? null : e.getSession().getId())
                .put("tellerId", e.getTeller() == null ? null : e.getTeller().getId())
                .put("cashierId", e.getCashier() == null ? null : e.getCashier().getId())
                .put("accountId", e.getAccount() == null ? null : e.getAccount().getId())
                .put("loanId", e.getLoanId())
                .put("transactionType", e.getTransactionType())
                .put("amount", e.getAmount())
                .put("currencyCode", e.getCurrencyCode())
                .put("referenceNumber", e.getReferenceNumber())
                .put("transactionDate", e.getTransactionDate())
                .build();
    }

    private static AuditValues auditOf(Cashier e) {
        return AuditValues.builder()
                .put("tellerId", e.getTeller() == null ? null : e.getTeller().getId())
                .put("staffId", e.getStaffId())
                .put("description", e.getDescription())
                .put("startDate", e.getStartDate())
                .put("endDate", e.getEndDate())
                .put("fullDay", e.isFullDay())
                .put("startTime", e.getStartTime())
                .put("endTime", e.getEndTime())
                .put("active", e.isActive())
                .build();
    }

    private static AuditValues auditOf(Teller e) {
        return AuditValues.builder()
                .put("name", e.getName())
                .put("description", e.getDescription())
                .put("branchCode", e.getBranchCode())
                .put("officeId", e.getOfficeId())
                .put("status", e.getStatus())
                .put("startDate", e.getStartDate())
                .put("endDate", e.getEndDate())
                .build();
    }
}
