package com.cba.customer;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Fills the customer name index at startup, before the app reports ready.
 *
 * <ul>
 *   <li><b>Key changed or first deploy</b> — the key check value in {@code customer_name_index_state}
 *       differs from the current key's: every customer is re-indexed (a rotated key makes every
 *       stored hash useless).</li>
 *   <li><b>Otherwise</b> — only customers with an empty index, e.g. created by a pod still running the
 *       code from before V71 during a rolling deploy.</li>
 * </ul>
 *
 * Names are decrypted through {@link CustomerRepository} (the converter's normal path, demo
 * {@code DEMO_ENC:} rows included) and only {@code name_index} is written, by JDBC: {@code version},
 * {@code updated_at} and {@code updated_by} don't move, because re-indexing isn't a change to the
 * customer. One transaction under an advisory lock, so two pods starting together don't both rebuild.
 * Logs counts only.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CustomerNameIndexRebuilder implements ApplicationRunner {

    static final int BATCH = 500;
    /** pg_advisory_xact_lock key: "V71" + 1. */
    static final long LOCK_KEY = 710_001L;

    private final CustomerNameIndex nameIndex;
    private final CustomerRepository customers;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final EntityManager entityManager;

    @Override
    public void run(ApplicationArguments args) {
        rebuild();
    }

    /** @return how many customers were indexed (0 when there was nothing to do) */
    public int rebuild() {
        Integer done = transactions.execute(status -> {
            jdbc.query("SELECT pg_advisory_xact_lock(?)", rs -> null, LOCK_KEY);
            String keyCheck = nameIndex.keyCheckValue();
            String stored = jdbc.query("SELECT key_check FROM customer_name_index_state WHERE id = 1",
                    rs -> rs.next() ? rs.getString(1) : null);
            boolean all = !Objects.equals(keyCheck, stored);
            int count = all ? indexAll() : indexEmpty();
            if (all) {
                jdbc.update("""
                        INSERT INTO customer_name_index_state (id, key_check, customers, rebuilt_at)
                        VALUES (1, ?, ?, now())
                        ON CONFLICT (id) DO UPDATE
                           SET key_check = EXCLUDED.key_check, customers = EXCLUDED.customers, rebuilt_at = now()""",
                        keyCheck, count);
                log.info("Customer name index rebuilt for {} customers ({})",
                        count, stored == null ? "first build" : "key changed");
            } else if (count > 0) {
                log.info("Customer name index filled for {} customers without one", count);
            }
            return count;
        });
        return done == null ? 0 : done;
    }

    private int indexAll() {
        int count = 0;
        Page<Customer> page;
        int number = 0;
        do {
            page = customers.findAll(PageRequest.of(number++, BATCH, Sort.by("id")));
            count += write(page.getContent());
            entityManager.clear();
        } while (page.hasNext());
        return count;
    }

    private int indexEmpty() {
        List<UUID> ids = jdbc.queryForList(
                "SELECT id FROM customers WHERE cardinality(name_index) = 0 ORDER BY id", UUID.class);
        int count = 0;
        for (int from = 0; from < ids.size(); from += BATCH) {
            count += write(customers.findAllById(ids.subList(from, Math.min(from + BATCH, ids.size()))));
            entityManager.clear();
        }
        return count;
    }

    private int write(List<Customer> batch) {
        jdbc.batchUpdate("UPDATE customers SET name_index = ? WHERE id = ?", new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                Customer c = batch.get(i);
                ps.setArray(1, ps.getConnection().createArrayOf("varchar", nameIndex.tokens(c.getFirstName(), c.getLastName())));
                ps.setObject(2, c.getId());
            }

            @Override
            public int getBatchSize() {
                return batch.size();
            }
        });
        return batch.size();
    }
}
