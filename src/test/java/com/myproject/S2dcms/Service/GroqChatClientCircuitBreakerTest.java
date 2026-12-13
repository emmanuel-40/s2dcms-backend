package com.myproject.S2dcms.Service;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Guards the wiring that makes the AI failure handling real.
 *
 * <p>Resilience4j applies {@code @CircuitBreaker} through a Spring AOP proxy, so the annotation only
 * fires when {@link GroqChatClient} is proxied and {@link GroqChatClient#chat(String, String)} is
 * called through that proxy. This test opens the {@code groq} breaker and asserts the call is
 * short-circuited before any HTTP attempt — if someone moves the annotation back onto a private
 * helper (or collapses the bean back into {@code AIComplaintService}), this fails loudly.
 */
@SpringBootTest
class GroqChatClientCircuitBreakerTest {

    @Autowired
    private GroqChatClient groqChatClient;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @AfterEach
    void resetBreaker() {
        circuitBreakerRegistry.circuitBreaker("groq").reset();
    }

    @Test
    @DisplayName("GroqChatClient is proxied and an open breaker fails fast with CallNotPermittedException")
    void circuitBreakerProxyIsAppliedAndFailsFastWhenOpen() {
        assertThat(AopUtils.isAopProxy(groqChatClient))
                .as("GroqChatClient must be AOP-proxied so @CircuitBreaker is applied")
                .isTrue();

        circuitBreakerRegistry.circuitBreaker("groq").transitionToOpenState();

        assertThatThrownBy(() -> groqChatClient.chat("system prompt", "user prompt"))
                .as("an open breaker must short-circuit before any HTTP call")
                .isInstanceOf(CallNotPermittedException.class);
    }
}
