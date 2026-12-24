package com.myproject.S2dcms.Service;

import com.myproject.S2dcms.Exception.QuotaExceededException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the Redis-backed abuse throttle and daily quota checks.
 * Redis is mocked; the fail-open behaviour is covered separately.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class QuotaServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private QuotaService quotaService;

    @BeforeEach
    void setUp() {
        quotaService = new QuotaService(redisTemplate);
        ReflectionTestUtils.setField(quotaService, "ipLimit", 2);
        ReflectionTestUtils.setField(quotaService, "ipWindowSeconds", 60);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void ipThrottleAllowsUpToLimitThenThrows() {
        // First call: key missing (increment returns null), then counts 1, 2, 3.
        when(valueOperations.increment(anyString())).thenReturn(null, 1L, 2L, 3L);

        quotaService.enforceIpThrottle("1.2.3.4");
        quotaService.enforceIpThrottle("1.2.3.4");
        quotaService.enforceIpThrottle("1.2.3.4");
        assertThrows(QuotaExceededException.class, () -> quotaService.enforceIpThrottle("1.2.3.4"));
    }

    @Test
    void dailyQuotaThrowsWhenLimitsAreExceeded() {
        // First check: global count 1, user count 1 (both within limit 1).
        when(valueOperations.increment(anyString())).thenReturn(1L, 1L);
        quotaService.checkDailyQuota("complaint", "a@test.com", 1, 1);

        // Second check: counts 2, 2 -> over the limit of 1.
        when(valueOperations.increment(anyString())).thenReturn(2L, 2L);
        assertThrows(QuotaExceededException.class, () -> quotaService.checkDailyQuota("complaint", "a@test.com", 1, 1));
    }

    @Test
    void dailyQuotaAllowsWhenUnderLimit() {
        when(valueOperations.increment(anyString())).thenReturn(1L, 1L);
        assertDoesNotThrow(() -> quotaService.checkDailyQuota("brevo-email", "a@test.com", 3, 15));
    }

    @Test
    void dailyQuotaFailsOpenWhenRedisIsDown() {
        when(valueOperations.increment(anyString())).thenThrow(new RuntimeException("Redis down"));
        assertDoesNotThrow(() -> quotaService.checkDailyQuota("complaint", "a@test.com", 1, 1));
        assertDoesNotThrow(() -> quotaService.enforceIpThrottle("1.2.3.4"));
    }
}
