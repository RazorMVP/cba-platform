package com.cba.common.reference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("ReferenceKind — prefix, width, growth")
class ReferenceKindTest {

    @Test
    @DisplayName("keeps today's prefixes and the demo data's widths")
    void formats() {
        assertThat(ReferenceKind.CUSTOMER.format(4)).isEqualTo("CUST-000004");
        assertThat(ReferenceKind.LOAN.format(2)).isEqualTo("001-LN-0000002");
        assertThat(ReferenceKind.PAYMENT.format(7)).isEqualTo("PAY-000007");
        assertThat(ReferenceKind.EXTERNAL_PAYMENT.format(7)).isEqualTo("EXT-00000007");
        assertThat(ReferenceKind.TRANSACTION.format(7)).isEqualTo("TXN-00000007");
        assertThat(ReferenceKind.HOLD.format(7)).isEqualTo("HLD-00000007");
        assertThat(ReferenceKind.CARD_HOLD.format(7)).isEqualTo("CHD-00000007");
        assertThat(ReferenceKind.CARD_DEBIT.format(7)).isEqualTo("CDB-00000007");
        assertThat(ReferenceKind.CARD_RELEASE_TOMBSTONE.format(7)).isEqualTo("CRV-00000007");
        assertThat(ReferenceKind.TELLER_CASH.format(7)).isEqualTo("CASH-00000007");
        assertThat(ReferenceKind.FRAUD_CASE.format(7)).isEqualTo("CASE-000007");
        assertThat(ReferenceKind.FIXED_DEPOSIT.format(7)).isEqualTo("001-FD-0000007");
        assertThat(ReferenceKind.RECURRING_DEPOSIT.format(7)).isEqualTo("001-RD-0000007");
        assertThat(ReferenceKind.SHARE_ACCOUNT.format(7)).isEqualTo("001-SH-0000007");
    }

    @Test
    @DisplayName("grows past the width instead of wrapping")
    void growsPastWidth() {
        assertThat(ReferenceKind.CUSTOMER.format(1_234_567)).isEqualTo("CUST-1234567");
        assertThat(ReferenceKind.LOAN.format(12_345_678)).isEqualTo("001-LN-12345678");
    }

    @Test
    @DisplayName("a sequence value below 1 is refused")
    void refusesNonPositive() {
        assertThatThrownBy(() -> ReferenceKind.CUSTOMER.format(0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("kinds that share a sequence write the same column and differ by prefix")
    void sharedSequenceOnlyForHolds() {
        Map<String, Set<ReferenceKind>> bySequence = Arrays.stream(ReferenceKind.values())
                .collect(Collectors.groupingBy(ReferenceKind::sequence, Collectors.toSet()));
        bySequence.forEach((seq, kinds) -> {
            if (kinds.size() > 1) {
                assertThat(seq).isEqualTo("hold_reference_seq");
                assertThat(kinds.stream().map(k -> k.format(1).substring(0, 4)).collect(Collectors.toSet()))
                        .hasSize(kinds.size());
            }
        });
    }
}
