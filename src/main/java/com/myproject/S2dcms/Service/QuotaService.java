package com.myproject.S2dcms.Service;

import com.myproject.S2dcms.Exception.QuotaExceededException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;

/**
 * Central abuse protection: a broad per-IP request throttle (stops strangers
 * from rapidly pressing buttons on any endpoint) plus daily per-user and
 * global quota checks (stops a single account from burning shared budgets).
 *
 * All counters live in Redis (shared by every instance). Redis failures fall
 * back to in-process counters (per running instance) so limits are still
 * enforced without failing open. PostgreSQL row locks and unique indexes
 * remain the authoritative safety boundary.
 */
@Service
public class QuotaService {

    private static final org.springframework.data.redis.core.script.DefaultRedisScript<Long> CONSUME_SCRIPT =
            new org.springframework.data.redis.core.script.DefaultRedisScript<>(
                    "local current = tonumber(redis.call('GET', KEYS[1]) or '0') " +
                    "local limit = tonumber(ARGV[1]) " +
                    "local ttl = tonumber(ARGV[2]) " +
                    "if current >= limit then return 0 end " +
                    "local nextv = redis.call('INCR', KEYS[1]) " +
                    "if nextv == 1 then redis.call('EXPIRE', KEYS[1], ttl) end " +
                    "if redis.call('TTL', KEYS[1]) < 0 then redis.call('EXPIRE', KEYS[1], ttl) end " +
                    "return 1",
                    Long.class);

    private final StringRedisTemplate redisTemplate;
    private final java.util.concurrent.ConcurrentHashMap<String, long[]> localCounters = new java.util.concurrent.ConcurrentHashMap<>();

    @Value("${abuse.ip.limit:30}")
    private int ipLimit;

    @Value("${abuse.ip.window-seconds:60}")
    private int ipWindowSeconds;

    public QuotaService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    private synchronized boolean localConsume(String key, int limit, int ttlSeconds) {
        long now = java.time.Instant.now().getEpochSecond();
        long[] entry = localCounters.get(key); // [count, expiresAtEpochSec]
        if (entry == null || entry[1] <= now) {
            localCounters.put(key, new long[]{1L, now + Math.max(1, ttlSeconds)});
            return limit > 0;
        }
        if (entry[0] >= limit) return false;
        entry[0] = entry[0] + 1L;
        return true;
    }

    private boolean tryConsume(String key, int limit, int ttlSeconds) {
        Long ok = redisTemplate.execute(CONSUME_SCRIPT, java.util.List.of(key), String.valueOf(limit), String.valueOf(ttlSeconds));
        if (ok == null) {
            throw new IllegalStateException("Redis quota script returned null");
        }
        return ok == 1L;
    }

    /** Broad per-IP throttle: at most {@code ipLimit} requests per window. */
    public void enforceIpThrottle(String ip) {
        try {
            String key = "abuse:ip:" + ip;
            if (!tryConsume(key, ipLimit, ipWindowSeconds)) {
                throw new QuotaExceededException(
                        "Too many requests in a short time. Please slow down and try again in a few seconds.",
                        ipWindowSeconds);
            }
        } catch (QuotaExceededException e) {
            throw e;
        } catch (Exception e) {
            // Redis unavailable: in-process fallback (per instance).
            System.out.println("QuotaService: rate limit counter unavailable, using in-process fallback: " + e.getMessage());
            if (!localConsume("abuse:ip:" + ip, ipLimit, ipWindowSeconds)) {
                throw new QuotaExceededException("Too many requests in a short time. Please slow down and try again in a few seconds.", ipWindowSeconds);
            }
        }
    }

    /**
     * Daily dual-bucket check: a request is allowed only if both the per-user and global
     * buckets are still below their limits. Each bucket is consumed atomically (Lua) so
     * concurrent requests cannot exceed the limit; on rejection, previously consumed
     * buckets in this call are refunded.
     */
    public void checkDailyQuota(String scope, String owner, int userLimit, int globalLimit) {
        try {
            String day = LocalDate.now(ZoneOffset.UTC).toString();
            String globalKey = "usage:global:" + scope + ":" + day;
            String userKey = (owner == null) ? null : "usage:user:" + scope + ":" + owner + ":" + day;
            int retryAfter = secondsUntilUtcMidnight();

            if (userKey != null && userLimit > 0 && !tryConsume(userKey, userLimit, 86400)) {
                String message = "You have reached your daily limit of " + userLimit
                        + " " + labelFor(scope) + ". Please try again in about "
                        + hoursUntilUtcMidnight() + " hours.";
                throw new QuotaExceededException(message, retryAfter);
            }
            if (globalLimit > 0 && !tryConsume(globalKey, globalLimit, 86400)) {
                if (userKey != null && userLimit > 0) {
                    refundOne(userKey);
                }
                String message = "You have reached the daily global limit of " + globalLimit
                        + " " + labelFor(scope) + ". Please try again in about "
                        + hoursUntilUtcMidnight() + " hours.";
                throw new QuotaExceededException(message, retryAfter);
            }
        } catch (QuotaExceededException e) {
            throw e;
        } catch (Exception e) {
            // Redis unavailable: in-process fallback (per instance).
            System.out.println("QuotaService: daily quota counter unavailable, using in-process fallback: " + e.getMessage());
            String day = LocalDate.now(ZoneOffset.UTC).toString();
            String globalKey = "usage:global:" + scope + ":" + day;
            String userKey = (owner == null) ? null : "usage:user:" + scope + ":" + owner + ":" + day;
            int retryAfter = secondsUntilUtcMidnight();
            if (userKey != null && userLimit > 0 && !localConsume(userKey, userLimit, 86400)) {
                throw new QuotaExceededException("You have reached your daily limit of " + userLimit + " " + labelFor(scope) + ". Please try again in about " + hoursUntilUtcMidnight() + " hours.", retryAfter);
            }
            if (globalLimit > 0 && !localConsume(globalKey, globalLimit, 86400)) {
                throw new QuotaExceededException("You have reached the daily global limit of " + globalLimit + " " + labelFor(scope) + ". Please try again in about " + hoursUntilUtcMidnight() + " hours.", retryAfter);
            }
        }
    }

    private void refundOne(String key) {
        try {
            redisTemplate.opsForValue().decrement(key);
        } catch (Exception ignored) {
        }
    }

    private long incrementCount(String key) {
        Long count = redisTemplate.opsForValue().increment(key);
        if (count == null) {
            redisTemplate.opsForValue().set(key, "1", 86400, TimeUnit.SECONDS);
            return 1L;
        }
        return count;
    }

    private String labelFor(String scope) {
        switch (scope) {
            case "brevo-email": return "brevo emails";
            case "complaint": return "complaints";
            case "complaint-reply": return "complaint replies";
            case "ai-write-complaint": return "ai complaint writes";
            default: return scope;
        }
    }

    private int secondsUntilUtcMidnight() {
        return (int) (86400L - (System.currentTimeMillis() / 1000 % 86400L));
    }

    private int hoursUntilUtcMidnight() {
        return secondsUntilUtcMidnight() / 3600;
    }
}
