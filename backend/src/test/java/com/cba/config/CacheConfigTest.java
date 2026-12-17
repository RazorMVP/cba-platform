package com.cba.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("CacheConfig — an unreachable cache is a miss, not an outage")
class CacheConfigTest {

    /** A cache whose every operation fails, as Redis does when it's down. */
    static class DownCache extends ConcurrentMapCache {
        DownCache() {
            super("tenants");
        }

        @Override
        public ValueWrapper get(Object key) {
            throw new IllegalStateException("Unable to connect to Redis");
        }

        @Override
        public void put(Object key, Object value) {
            throw new IllegalStateException("Unable to connect to Redis");
        }

        @Override
        public void evict(Object key) {
            throw new IllegalStateException("Unable to connect to Redis");
        }

        @Override
        public void clear() {
            throw new IllegalStateException("Unable to connect to Redis");
        }
    }

    static class Tenants {
        private final AtomicInteger loads = new AtomicInteger();

        /** Read through a method: the caching proxy's own fields are never set. */
        public int loads() {
            return loads.get();
        }

        @Cacheable("tenants")
        public String byCode(String code) {
            loads.incrementAndGet();
            return "tenant " + code;
        }

        @CacheEvict(value = "tenants", allEntries = true)
        public void configChanged() {
        }
    }

    @Configuration
    @EnableCaching
    @Import(CacheConfig.class)
    static class Context {
        @Bean
        CacheManager cacheManager() {
            SimpleCacheManager manager = new SimpleCacheManager();
            manager.setCaches(List.<Cache>of(new DownCache()));
            return manager;
        }

        @Bean
        Tenants tenants() {
            return new Tenants();
        }
    }

    @Test
    @DisplayName("read and write failures: the method runs and its result is returned")
    void lookupStillWorks() {
        try (var ctx = new AnnotationConfigApplicationContext(Context.class)) {
            Tenants tenants = ctx.getBean(Tenants.class);
            assertThat(tenants.byCode("CBA_NG")).isEqualTo("tenant CBA_NG");
            assertThat(tenants.byCode("CBA_NG")).isEqualTo("tenant CBA_NG");
            assertThat(tenants.loads()).isEqualTo(2);
        }
    }

    @Test
    @DisplayName("an eviction failure fails the change, so no stale entry outlives the outage")
    void evictionFailureFails() {
        try (var ctx = new AnnotationConfigApplicationContext(Context.class)) {
            assertThatThrownBy(() -> ctx.getBean(Tenants.class).configChanged())
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("Redis");
        }
    }
}
