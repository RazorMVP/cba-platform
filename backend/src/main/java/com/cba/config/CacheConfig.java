package com.cba.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Configuration;

/**
 * A cache that can't be reached is a miss, not an outage. Spring's default handler rethrows, so
 * with Redis down every {@code @Cacheable} lookup failed its request — today the tenant lookup
 * behind account opening, transfers and beneficiaries (found by AuditPersonalDataIT, whose test
 * profile had no cache to reach).
 *
 * <ul>
 *   <li><b>get / put fail</b> — logged; the method runs and its result is returned uncached.</li>
 *   <li><b>evict / clear fail</b> — rethrown: the change that needed the eviction fails, rather
 *       than leaving an entry that would be served stale once Redis is back (the caches have no
 *       expiry).</li>
 * </ul>
 */
@Slf4j
@Configuration
public class CacheConfig implements CachingConfigurer {

    @Override
    public CacheErrorHandler errorHandler() {
        return new MissOnFailure();
    }

    static final class MissOnFailure implements CacheErrorHandler {

        @Override
        public void handleCacheGetError(RuntimeException e, Cache cache, Object key) {
            log.warn("Cache '{}' unavailable on read — loading from the database: {}", cache.getName(), e.toString());
        }

        @Override
        public void handleCachePutError(RuntimeException e, Cache cache, Object key, Object value) {
            log.warn("Cache '{}' unavailable on write — result not cached: {}", cache.getName(), e.toString());
        }

        @Override
        public void handleCacheEvictError(RuntimeException e, Cache cache, Object key) {
            throw e;
        }

        @Override
        public void handleCacheClearError(RuntimeException e, Cache cache) {
            throw e;
        }
    }
}
