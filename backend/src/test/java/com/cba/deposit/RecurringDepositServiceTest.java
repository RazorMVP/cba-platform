package com.cba.deposit;

import com.cba.common.exception.CbaException;
import com.cba.customer.Customer;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("RecurringDepositService — unit tests")
class RecurringDepositServiceTest {

    @Mock RecurringDepositProductRepository productRepository;
    @Mock RecurringDepositAccountRepository accountRepository;
    @Mock EntityManager entityManager;
    @Mock com.cba.common.reference.ReferenceNumbers referenceNumbers;
    @Mock com.cba.audit.AuditLogService auditLogService;

    @InjectMocks RecurringDepositService service;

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


    private UUID productId;
    private UUID accountId;
    private RecurringDepositProduct product;
    private RecurringDepositAccount account;
    private Customer customer;

    @BeforeEach
    void setUp() {
        productId = UUID.randomUUID();
        accountId = UUID.randomUUID();

        product = new RecurringDepositProduct();
        product.setId(productId);
        product.setName("Monthly RD");
        product.setShortName("RD01");
        product.setCurrencyCode("USD");
        product.setNominalAnnualInterestRate(new BigDecimal("7.00"));
        product.setMandatoryRecommendedDepositAmount(new BigDecimal("500.00"));
        product.setMinDepositAmount(new BigDecimal("1000.00"));
        product.setMinDepositTerm(12);
        product.setPrePenaltyApplicable(false);

        customer = new Customer();
        customer.setId(UUID.randomUUID());
        customer.setKycStatus(com.cba.customer.KycStatus.ACTIVE);

        account = new RecurringDepositAccount();
        account.setId(accountId);
        account.setAccountNumber("001-XX-0000001");
        account.setCustomer(customer);
        account.setProduct(product);
        account.setMandatoryRecommendedDepositAmount(new BigDecimal("500.00"));
        account.setStatus(RecurringDepositAccount.Status.SUBMITTED);
    }

    @Nested
    @DisplayName("Product CRUD")
    class ProductCrud {

        @Test
        @DisplayName("listProducts returns page of products")
        void listProducts_returnsPage() {
            when(productRepository.findAll(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(product)));

            Page<RecurringDepositProduct> result = service.listProducts(Pageable.unpaged());
            assertThat(result.getContent()).hasSize(1);
        }

        @Test
        @DisplayName("getProduct returns product when found")
        void getProduct_found() {
            when(productRepository.findById(productId)).thenReturn(Optional.of(product));
            assertThat(service.getProduct(productId).getShortName()).isEqualTo("RD01");
        }

        @Test
        @DisplayName("getProduct throws when not found")
        void getProduct_notFound_throws() {
            when(productRepository.findById(productId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.getProduct(productId))
                .isInstanceOf(CbaException.class);
        }

        @Test
        @DisplayName("createProduct saves new product")
        void createProduct_success() {
            when(productRepository.save(any())).thenReturn(product);

            RecurringDepositService.CreateRdProductRequest req = new RecurringDepositService.CreateRdProductRequest(
                "Monthly RD", "RD01", null, "USD",
                new BigDecimal("500.00"),
                new BigDecimal("100.00"), new BigDecimal("10000.00"),
                new BigDecimal("7.00"), 12, 36, false, null
            );
            assertThat(service.createProduct(req)).isNotNull();
        }

        @Test
        @DisplayName("updateProduct updates and saves")
        void updateProduct_success() {
            when(productRepository.findById(productId)).thenReturn(Optional.of(product));
            when(productRepository.save(any())).thenReturn(product);

            RecurringDepositService.CreateRdProductRequest req = new RecurringDepositService.CreateRdProductRequest(
                "Updated RD", "RD01", null, "USD",
                new BigDecimal("1000.00"),
                new BigDecimal("200.00"), null,
                new BigDecimal("8.00"), 6, null, false, null
            );
            assertThat(service.updateProduct(productId, req)).isNotNull();
        }

        @Test
        @DisplayName("deleteProduct removes product")
        void deleteProduct_success() {
            when(productRepository.findById(productId)).thenReturn(Optional.of(product));

            assertThatCode(() -> service.deleteProduct(productId)).doesNotThrowAnyException();
            verify(productRepository).delete(product);
        }
    }

    @Nested
    @DisplayName("Accounts (A.1)")
    class Accounts {

        private RecurringDepositService.SubmitRdRequest request(BigDecimal amount, int period, RecurringDepositProduct.TermType type) {
            return new RecurringDepositService.SubmitRdRequest(customer.getId(), productId, amount, period, type, null);
        }

        private void submittable() {
            when(entityManager.find(Customer.class, customer.getId())).thenReturn(customer);
            when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        }

        @Test
        @DisplayName("listAccounts maps each account to the response — ids, never the customer")
        void listAccounts() {
            when(accountRepository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of(account)));
            RecurringDepositAccountResponse r = service.listAccounts(null, Pageable.unpaged()).getContent().get(0);
            assertThat(r.customerId()).isEqualTo(customer.getId());
            assertThat(r.productName()).isEqualTo(product.getName());

            UUID other = UUID.randomUUID();
            when(accountRepository.findByCustomerId(eq(other), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));
            assertThat(service.listAccounts(other, Pageable.unpaged()).getContent()).isEmpty();
        }

        @Test
        @DisplayName("getAccountResponse: found, or 404")
        void getAccount() {
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));
            assertThat(service.getAccountResponse(accountId).accountNumber()).isEqualTo("001-XX-0000001");
            UUID missing = UUID.randomUUID();
            when(accountRepository.findById(missing)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.getAccountResponse(missing)).isInstanceOf(CbaException.class);
        }

        @Test
        @DisplayName("submitApplication: number from the sequence, the product's currency and rate, audited")
        void submit() {
            submittable();
            product.setCurrencyCode("KES");
            when(referenceNumbers.next(com.cba.common.reference.ReferenceKind.RECURRING_DEPOSIT))
                    .thenReturn("001-RD-0000042");
            when(accountRepository.save(any())).thenAnswer(inv -> {
                RecurringDepositAccount a = inv.getArgument(0);
                a.setId(accountId);
                return a;
            });

            RecurringDepositAccountResponse r = service.submitApplication(request(new BigDecimal("5000.00"), 12, RecurringDepositProduct.TermType.MONTHS));

            assertThat(r.accountNumber()).isEqualTo("001-RD-0000042");
            assertThat(r.status()).isEqualTo(RecurringDepositAccount.Status.SUBMITTED);
            assertThat(r.currencyCode()).isEqualTo("KES");
            assertThat(r.nominalAnnualInterestRate()).isEqualByComparingTo(product.getNominalAnnualInterestRate());
            assertThat(r.maturityInstruction()).isEqualTo(RecurringDepositAccount.MaturityInstruction.HOLD_AMOUNT_IN_SAVINGS);
            verify(auditLogService).log(eq("RecurringDepositAccount"), eq(accountId.toString()), eq("SUBMIT"),
                    isNull(com.cba.audit.AuditValues.class), any(com.cba.audit.AuditValues.class));
        }

        @Test
        @DisplayName("submitApplication refuses: unknown customer, KYC not done, inactive product, amount or term out of range")
        void submitRefusals() {
            when(entityManager.find(Customer.class, customer.getId())).thenReturn(null);
            assertThatThrownBy(() -> service.submitApplication(request(new BigDecimal("5000.00"), 12, RecurringDepositProduct.TermType.MONTHS)))
                    .isInstanceOf(CbaException.class);

            submittable();
            customer.setKycStatus(com.cba.customer.KycStatus.PENDING_KYC);
            assertCode(() -> service.submitApplication(request(new BigDecimal("5000.00"), 12, RecurringDepositProduct.TermType.MONTHS)), "CUSTOMER_NOT_KYC_ACTIVE");
            customer.setKycStatus(com.cba.customer.KycStatus.ACTIVE);

            product.setActive(false);
            assertCode(() -> service.submitApplication(request(new BigDecimal("5000.00"), 12, RecurringDepositProduct.TermType.MONTHS)), "PRODUCT_INACTIVE");
            product.setActive(true);

            assertCode(() -> service.submitApplication(request(new BigDecimal("999.99"), 12, RecurringDepositProduct.TermType.MONTHS)), "AMOUNT_OUT_OF_RANGE");
            assertCode(() -> service.submitApplication(request(new BigDecimal("5000.00"), 11, RecurringDepositProduct.TermType.MONTHS)), "TERM_OUT_OF_RANGE");
            assertCode(() -> service.submitApplication(request(new BigDecimal("5000.00"), 0, RecurringDepositProduct.TermType.MONTHS)), "TERM_OUT_OF_RANGE");
            verify(accountRepository, never()).save(any());
            verifyNoInteractions(referenceNumbers);
        }

        @Test
        @DisplayName("approve and reject decide a SUBMITTED application only")
        void decide() {
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));
            when(accountRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            assertThat(service.command(accountId, "approve").status()).isEqualTo(RecurringDepositAccount.Status.APPROVED);
            assertThat(account.getApprovedOnDate()).isNotNull();
            assertCode(() -> service.command(accountId, "approve"), "INVALID_ACCOUNT_STATE");
            assertCode(() -> service.command(accountId, "reject"), "INVALID_ACCOUNT_STATE");

            account.setStatus(RecurringDepositAccount.Status.SUBMITTED);
            assertThat(service.command(accountId, "reject").status()).isEqualTo(RecurringDepositAccount.Status.REJECTED);
            assertThat(account.getRejectedOnDate()).isNotNull();
        }

        @Test
        @DisplayName("activate, mature and prematureClose move money: 501, nothing saved; an unknown command is 400")
        void moneyCommandsNotBuilt() {
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));
            account.setStatus(RecurringDepositAccount.Status.APPROVED);
            for (String command : List.of("activate", "mature", "prematureClose")) {
                assertThatThrownBy(() -> service.command(accountId, command))
                        .isInstanceOfSatisfying(CbaException.class, e -> {
                            assertThat(e.getErrorCode()).isEqualTo("NOT_BUILT_YET");
                            assertThat(e.getHttpStatus().value()).isEqualTo(501);
                        });
            }
            assertCode(() -> service.command(accountId, "explode"), "UNKNOWN_COMMAND");
            assertThat(account.getStatus()).isEqualTo(RecurringDepositAccount.Status.APPROVED);
            verify(accountRepository, never()).save(any());
            verifyNoInteractions(auditLogService);
        }
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CbaException.class, e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }
}
