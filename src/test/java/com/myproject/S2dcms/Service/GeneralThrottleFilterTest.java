package com.myproject.S2dcms.Service;

import com.myproject.S2dcms.Exception.QuotaExceededException;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GeneralThrottleFilterTest {

    @Mock
    private QuotaService quotaService;

    @Mock
    private FilterChain chain;

    private GeneralThrottleFilter filter;

    @BeforeEach
    void setUp() {
        filter = new GeneralThrottleFilter(quotaService);
    }

    @Test
    void optionsPreflightIsNotCounted() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("OPTIONS", "/api/auth/login");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        verifyNoInteractions(quotaService);
        verify(chain).doFilter(request, response);
    }

    @Test
    void quotaExceededReturns429WithRetryAfter() throws Exception {
        doThrow(new QuotaExceededException("Too many requests in a short time.", 60))
                .when(quotaService).enforceIpThrottle(anyString());

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        assertEquals(429, response.getStatus());
        assertEquals("60", response.getHeader("Retry-After"));
        verify(chain, never()).doFilter(request, response);
    }

    @Test
    void underLimitPassesRequestThrough() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/me");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        verify(quotaService).enforceIpThrottle("127.0.0.1");
        verify(chain).doFilter(request, response);
    }
}
