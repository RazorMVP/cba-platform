package com.cba.share;

import com.cba.audit.AuditLogService;
import com.cba.audit.AuditValues;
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
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("ShareService — unit tests")
class ShareServiceTest {

    @Mock ShareProductRepository productRepository;
    @Mock ShareAccountRepository accountRepository;
    @Mock ShareAccountTransactionRepository transactionRepository;
    @Mock EntityManager entityManager;
    @Mock AuditLogService auditLogService;
    @Mock com.cba.common.reference.ReferenceNumbers referenceNumbers;

    @InjectMocks ShareService shareService;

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
    private ShareProduct product;
    private ShareAccount account;
    private Customer customer;

    @BeforeEach
    void setUp() {
        productId = UUID.randomUUID();
        accountId = UUID.randomUUID();

        product = new ShareProduct();
        product.setId(productId);
        product.setName("Employee Shares");
        product.setShortName("EMPL");
        product.setCurrencyCode("USD");
        product.setUnitPrice(new BigDecimal("10.00"));
        product.setSharesIssued(0L);

        product.setTotalShares(1000L);
        product.setMinimumShares(10L);
        product.setMaximumShares(500L);

        customer = new Customer();
        customer.setId(UUID.randomUUID());
        customer.setKycStatus(com.cba.customer.KycStatus.ACTIVE);

        account = new ShareAccount();
        account.setId(accountId);
        account.setAccountNumber("001-SH-0000001");
        account.setCustomer(customer);
        account.setProduct(product);
        account.setStatus(ShareAccount.Status.SUBMITTED);
        account.setRequestedShares(100L);
        account.setApprovedShares(100L);
        account.setUnitPrice(new BigDecimal("10.00"));
        account.setTotalSharesHeld(0L);
    }

    @Nested
    @DisplayName("Share Products")
    class ShareProducts {

        @Test
        @DisplayName("listProducts returns page of products")
        void listProducts_returnsPage() {
            when(productRepository.findAll(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(product)));

            Page<ShareProduct> result = shareService.listProducts(Pageable.unpaged());
            assertThat(result.getContent()).hasSize(1);
        }

        @Test
        @DisplayName("getProduct returns product when found")
        void getProduct_found() {
            when(productRepository.findById(productId)).thenReturn(Optional.of(product));
            ShareProduct result = shareService.getProduct(productId);
            assertThat(result.getShortName()).isEqualTo("EMPL");
        }

        @Test
        @DisplayName("getProduct throws when not found")
        void getProduct_notFound_throws() {
            when(productRepository.findById(productId)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> shareService.getProduct(productId))
                .isInstanceOf(CbaException.class);
        }

        @Test
        @DisplayName("createProduct saves new product")
        void createProduct_success() {
            when(productRepository.existsByShortName("EMPL")).thenReturn(false);
            when(productRepository.save(any())).thenReturn(product);

            ShareService.CreateShareProductRequest req = new ShareService.CreateShareProductRequest(
                "Employee Shares", "EMPL", null, "USD",
                10000L, new BigDecimal("10.00"), 1L, 10L, 10000L,
                null, null, null, null, false
            );
            ShareProduct result = shareService.createProduct(req);
            assertThat(result.getShortName()).isEqualTo("EMPL");
            verify(auditLogService).log(eq("ShareProduct"), any(), eq("CREATE"), isNull(), any(AuditValues.class));
        }

        @Test
        @DisplayName("createProduct throws when short name already exists")
        void createProduct_duplicateShortName_throws() {
            when(productRepository.existsByShortName("EMPL")).thenReturn(true);

            ShareService.CreateShareProductRequest req = new ShareService.CreateShareProductRequest(
                "Employee Shares", "EMPL", null, "USD",
                10000L, new BigDecimal("10.00"), 1L, 10L, 10000L,
                null, null, null, null, false
            );
            assertThatThrownBy(() -> shareService.createProduct(req))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("already exists");
        }

        @Test
        @DisplayName("updateProduct updates and saves product")
        void updateProduct_success() {
            when(productRepository.findById(productId)).thenReturn(Optional.of(product));
            when(productRepository.save(any())).thenReturn(product);

            // Keep same shortName so existsByShortName is not called
            ShareService.CreateShareProductRequest req = new ShareService.CreateShareProductRequest(
                "Updated Shares", "EMPL", null, "USD",
                20000L, new BigDecimal("12.00"), 1L, 10L, 20000L,
                null, null, null, null, false
            );
            ShareProduct result = shareService.updateProduct(productId, req);
            assertThat(result).isNotNull();
        }

        @Test
        @DisplayName("deleteProduct removes product")
        void deleteProduct_success() {
            when(productRepository.findById(productId)).thenReturn(Optional.of(product));

            assertThatCode(() -> shareService.deleteProduct(productId))
                .doesNotThrowAnyException();
            verify(productRepository).delete(product);
        }
    }

    @Nested
    @DisplayName("Share accounts (A.1)")
    class ShareAccounts {

        private ShareService.ApplySharesRequest request(long shares) {
            return new ShareService.ApplySharesRequest(customer.getId(), productId, shares);
        }

        private void appliable() {
            when(entityManager.find(Customer.class, customer.getId())).thenReturn(customer);
            when(productRepository.findById(productId)).thenReturn(Optional.of(product));
        }

        @Test
        @DisplayName("applyForShares: number from the sequence, product currency and price, no shares approved yet")
        void apply() {
            appliable();
            product.setCurrencyCode("NGN");
            when(referenceNumbers.next(com.cba.common.reference.ReferenceKind.SHARE_ACCOUNT)).thenReturn("001-SH-0000042");
            when(accountRepository.save(any())).thenAnswer(inv -> {
                ShareAccount a = inv.getArgument(0);
                a.setId(accountId);
                return a;
            });

            ShareAccountResponse r = shareService.applyForShares(request(100));

            assertThat(r.accountNumber()).isEqualTo("001-SH-0000042");
            assertThat(r.status()).isEqualTo(ShareAccount.Status.SUBMITTED);
            assertThat(r.currencyCode()).isEqualTo("NGN");
            assertThat(r.unitPrice()).isEqualByComparingTo("10.00");
            assertThat(r.approvedShares()).isZero();
            assertThat(r.customerId()).isEqualTo(customer.getId());
        }

        @Test
        @DisplayName("applyForShares refuses: KYC not done, inactive product, shares out of range or more than are left")
        void applyRefusals() {
            when(entityManager.find(Customer.class, customer.getId())).thenReturn(null);
            assertThatThrownBy(() -> shareService.applyForShares(request(100))).isInstanceOf(CbaException.class);

            appliable();
            customer.setKycStatus(com.cba.customer.KycStatus.PENDING_KYC);
            assertCode(() -> shareService.applyForShares(request(100)), "CUSTOMER_NOT_KYC_ACTIVE");
            customer.setKycStatus(com.cba.customer.KycStatus.ACTIVE);

            product.setActive(false);
            assertCode(() -> shareService.applyForShares(request(100)), "PRODUCT_INACTIVE");
            product.setActive(true);

            assertCode(() -> shareService.applyForShares(request(0)), "SHARES_OUT_OF_RANGE");
            assertCode(() -> shareService.applyForShares(request(9)), "SHARES_OUT_OF_RANGE");
            assertCode(() -> shareService.applyForShares(request(501)), "SHARES_OUT_OF_RANGE");
            product.setSharesIssued(950L);
            assertCode(() -> shareService.applyForShares(request(51)), "SHARES_OUT_OF_RANGE");
            verify(accountRepository, never()).save(any());
        }

        @Test
        @DisplayName("approve gives the requested shares; approve and reject need a SUBMITTED application")
        void decide() {
            account.setApprovedShares(0L);
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));
            when(accountRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            ShareAccountResponse approved = shareService.command(accountId, "approve");
            assertThat(approved.status()).isEqualTo(ShareAccount.Status.APPROVED);
            assertThat(approved.approvedShares()).isEqualTo(100L);
            assertCode(() -> shareService.command(accountId, "reject"), "INVALID_ACCOUNT_STATE");

            account.setStatus(ShareAccount.Status.SUBMITTED);
            assertThat(shareService.command(accountId, "reject").status()).isEqualTo(ShareAccount.Status.REJECTED);
            assertThat(account.getRejectedOnDate()).isNotNull();
        }

        @Test
        @DisplayName("activate, close, purchase and redeem move money: 501, nothing changes")
        void moneyNotBuilt() {
            account.setStatus(ShareAccount.Status.APPROVED);
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));
            for (String command : List.of("activate", "close")) {
                assertCode(() -> shareService.command(accountId, command), "NOT_BUILT_YET");
            }
            for (String type : List.of("purchase", "redeem")) {
                assertCode(() -> shareService.transaction(accountId, type), "NOT_BUILT_YET");
            }
            assertCode(() -> shareService.command(accountId, "explode"), "UNKNOWN_COMMAND");
            assertCode(() -> shareService.transaction(accountId, "gift"), "UNKNOWN_TRANSACTION_TYPE");
            assertThat(product.getSharesIssued()).isZero();
            verify(accountRepository, never()).save(any());
            verifyNoInteractions(transactionRepository);
        }

        @Test
        @DisplayName("getTransactions maps each transaction to the response")
        void transactions() {
            ShareAccountTransaction t = new ShareAccountTransaction();
            t.setId(UUID.randomUUID());
            t.setShareAccount(account);
            t.setTransactionType(ShareAccountTransaction.TransactionType.PURCHASE);
            t.setNumberOfShares(5L);
            t.setUnitPrice(new BigDecimal("10.00"));
            t.setTotalAmount(new BigDecimal("50.00"));
            when(accountRepository.findById(accountId)).thenReturn(Optional.of(account));
            when(transactionRepository.findByShareAccountId(eq(accountId), any(Pageable.class)))
                    .thenReturn(new PageImpl<>(List.of(t)));
            ShareTransactionResponse r = shareService.getTransactions(accountId, Pageable.unpaged()).getContent().get(0);
            assertThat(r.shareAccountId()).isEqualTo(accountId);
            assertThat(r.totalAmount()).isEqualByComparingTo("50.00");
        }
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CbaException.class, e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }
}
