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
 * All counters live in Redis (shared by every instance). Every Redis
 * operation is fail-open: when Redis is unavailable the checks are skipped,
 * so the API keeps working while PostgreSQL row locks and unique indexes
 * remain the authoritative safety boundary.
 */
@Service
public class QuotaService {

    private final StringRedisTemplate redisTemplate;

    @Value("${abuse.ip.limit:30}")
    private int ipLimit;

    @Value("${abuse.ip.window-seconds:60}")
    private int ipWindowSeconds;

    public QuotaService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /** Broad per-IP throttle: at most {@code ipLimit} requests per window. */
    public void enforceIpThrottle(String ip) {
        try {
            String key = "abuse:ip:" + ip;
            Long count = redisTemplate.opsForValue().increment(key);
            if (count == null) {
                // Key did not exist: create it with a TTL so it resets by window.
                redisTemplate.opsForValue().set(key, "1", ipWindowSeconds, TimeUnit.SECONDS);
            } else if (count == 1L) {
                // First hit on an existing key: (re)arm the window.
                redisTemplate.expire(key, ipWindowSeconds, TimeUnit.SECONDS);
            }
            if (count != null && count > ipLimit) {
                throw new QuotaExceededException(
                        "Too many requests in a short time. Please slow down and try again in a few seconds.",
                        ipWindowSeconds);
            }
        } catch (QuotaExceededException e) {
            throw e;
        } catch (Exception e) {
            // Redis unavailable: fail open.
            System.out.println("QuotaService: rate limit counter unavailable, failing open: " + e.getMessage());
        }
    }

    /**
     * Daily dual-bucket check: a request is allowed only if both the global
     * bucket and the per-user (owner) bucket are still below their limits.
     * The buckets reset at UTC midnight (the day is part of the key).
     */
    public void checkDailyQuota(String scope, String owner, int userLimit, int globalLimit) {
        try {
            String day = LocalDate.now(ZoneOffset.UTC).toString();
            String globalKey = "usage:global:" + scope + ":" + day;
            String userKey = (owner == null) ? null : "usage:user:" + scope + ":" + owner + ":" + day;

            long globalCount = incrementCount(globalKey);
            long userCount = (userKey == null) ? 1L : incrementCount(userKey);

            if (globalCount > globalLimit || (userKey != null && userCount > userLimit)) {
                int retryAfter = secondsUntilUtcMidnight();
                String message;
                if (globalCount > globalLimit) {
                    message = "You have reached the daily global limit of " + globalLimit
                            + " " + labelFor(scope) + ". Please try again in about "
                            + hoursUntilUtcMidnight() + " hours.";
                } else {
                    message = "You have reached your daily limit of " + userLimit
                            + " " + labelFor(scope) + ". Please try again in about "
                            + hoursUntilUtcMidnight() + " hours.";
                }
                throw new QuotaExceededException(message, retryAfter);
            }
        } catch (QuotaExceededException e) {
            throw e;
        } catch (Exception e) {
            // Redis unavailable: fail open.
            System.out.println("QuotaService: daily quota counter unavailable, failing open: " + e.getMessage());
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
