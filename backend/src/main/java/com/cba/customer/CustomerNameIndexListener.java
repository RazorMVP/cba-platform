package com.cba.customer;

import jakarta.persistence.PostLoad;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Keeps {@link Customer#getNameIndex()} in step with the name on every JPA write — create, profile
 * update, bulk import — so no writer can forget it. A Spring bean (Spring Boot gives Hibernate its
 * bean container), like {@code account.TransactionBalanceListener}.
 *
 * <p>Re-indexes only when the name changed since load (or the row has no index yet): the index holds
 * random padding, so rebuilding it on every update would change the array each flush and make the
 * customer look dirty again.
 */
@Component
@RequiredArgsConstructor
public class CustomerNameIndexListener {

    private final CustomerNameIndex nameIndex;

    @PostLoad
    void loaded(Customer customer) {
        customer.setIndexedNames(names(customer));
    }

    @PrePersist
    @PreUpdate
    void writing(Customer customer) {
        String names = names(customer);
        String[] current = customer.getNameIndex();
        if (current == null || current.length == 0 || !Objects.equals(names, customer.getIndexedNames())) {
            customer.setNameIndex(nameIndex.tokens(customer.getFirstName(), customer.getLastName()));
            customer.setIndexedNames(names);
        }
    }

    /** The text {@link CustomerNameIndex#tokens} indexes: equal text means equal tokens. */
    private static String names(Customer customer) {
        return customer.getFirstName() + " " + customer.getLastName();
    }
}
