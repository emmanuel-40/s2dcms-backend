package com.myproject.S2dcms.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myproject.S2dcms.Exception.AiProviderException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Resilient HTTP client for the Groq (OpenAI-compatible) chat-completions API.
 *
 * <p>This lives in its own bean on purpose. Resilience4j's {@link CircuitBreaker} is applied by a
 * Spring AOP proxy, so it only intercepts a call when the method is {@code public} <em>and</em> the
 * caller goes through the proxy (i.e. an injected reference to this bean). Putting the annotation on
 * a {@code private} helper that {@code AIComplaintService} calls on {@code this} would silently
 * bypass the circuit breaker.
 */
@Service
public class GroqChatClient {

    private static final Logger logger = LoggerFactory.getLogger(GroqChatClient.class);

    private static final int MAX_ATTEMPTS = 3;

    private static final long BASE_BACKOFF_MS = 500L;
    private static final long MAX_JITTER_MS = 300L;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String groqModel;

    public GroqChatClient(
            RestClient.Builder restClientBuilder,
            ObjectMapper objectMapper,
            @Value("${spring.ai.openai.api-key}") String groqApiKey,
            @Value("${spring.ai.openai.base-url}") String groqBaseUrl,
            @Value("${spring.ai.openai.chat.options.model}") String groqModel,
            @Value("${ai.request.connect-timeout:3s}") Duration connectTimeout,
            @Value("${ai.request.read-timeout:8s}") Duration readTimeout
    ) {
        /*
         * Fail fast on hung provider.
         */
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        this.restClient = restClientBuilder
                .baseUrl(groqBaseUrl)
                .requestFactory(requestFactory)
                .defaultHeader("Authorization", "Bearer " + groqApiKey)
                .build();
        this.objectMapper = objectMapper;
        this.groqModel = groqModel;
    }

    /**
     * Sends one logical chat completion, retrying transient failures up to {@link #MAX_ATTEMPTS}.
     *
     * <p>The circuit breaker wraps the whole logical operation: a sustained Groq outage opens the
     * breaker instead of hammering the provider on every incoming request. When the breaker is open
     * the proxy throws {@code CallNotPermittedException} before this method runs; callers translate
     * that into the usual {@code 503 + Retry-After} contract via {@link AiProviderException}.
     */
    @CircuitBreaker(name = "groq")
    public String chat(String systemPrompt, String userPrompt) {
        int attempts = 0;
        Throwable lastError = null;

        while (attempts < MAX_ATTEMPTS) {
            attempts++;
            try {
                logger.info("Calling Groq API with model: {} (attempt {}/{})", groqModel, attempts, MAX_ATTEMPTS);

                Map<String, Object> requestBody = Map.of(
                        "model", groqModel,
                        "messages", List.of(
                                Map.of("role", "system", "content", systemPrompt),
                                Map.of("role", "user", "content", userPrompt)
                        )
                );

                String response = restClient.post()
                        .uri("/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(requestBody)
                        .retrieve()
                        .body(String.class);

                if (response != null) {
                    JsonNode root = objectMapper.readTree(response);
                    JsonNode choices = root.path("choices");
                    if (choices.isArray() && choices.size() > 0) {
                        String content = choices.get(0).path("message").path("content").asText();
                        logger.info("Successfully received response from Groq API");
                        return content;
                    }
                }

                throw AiProviderException.unexpectedResponse();
            } catch (AiProviderException e) {
                /*
                 * Already classified; do not retry.
                 */
                throw e;
            } catch (HttpClientErrorException.TooManyRequests e) {
                lastError = e;
                long waitMs = parseRetryAfter(e.getResponseHeaders().getFirst(HttpHeaders.RETRY_AFTER));
                if (attempts >= MAX_ATTEMPTS) {
                    logger.warn("Groq 429 rate limited — max attempts ({}) reached", MAX_ATTEMPTS);
                    throw AiProviderException.from(e);
                }
                logger.warn("Groq 429 rate limited — retrying in {}ms (attempt {}/{})",
                        waitMs, attempts, MAX_ATTEMPTS);
                sleep(waitMs);
            } catch (HttpClientErrorException e) {
                lastError = e;
                /*
                 * Client errors (non-429) not retryable.
                 */
                throw AiProviderException.from(e);
            } catch (HttpServerErrorException e) {
                lastError = e;
                if (attempts >= MAX_ATTEMPTS) {
                    logger.warn("Groq 5xx error — max attempts ({}) reached", MAX_ATTEMPTS);
                    throw AiProviderException.from(e);
                }
                long delayMs = backoffWithJitter(attempts - 1);
                logger.warn("Groq 5xx error — retrying in {}ms (attempt {}/{})",
                        delayMs, attempts, MAX_ATTEMPTS);
                sleep(delayMs);
            } catch (ResourceAccessException e) {
                lastError = e;
                if (attempts >= MAX_ATTEMPTS) {
                    logger.warn("Groq connectivity error — max attempts ({}) reached", MAX_ATTEMPTS);
                    throw AiProviderException.from(e);
                }
                long delayMs = backoffWithJitter(attempts - 1);
                logger.warn("Groq connectivity error — retrying in {}ms (attempt {}/{})",
                        delayMs, attempts, MAX_ATTEMPTS);
                sleep(delayMs);
            } catch (Exception e) {
                lastError = e;
                if (attempts >= MAX_ATTEMPTS) {
                    logger.warn("Groq unexpected error — max attempts ({}) reached", MAX_ATTEMPTS);
                    throw AiProviderException.from(e);
                }
                long delayMs = backoffWithJitter(attempts - 1);
                logger.warn("Groq unexpected error — retrying in {}ms (attempt {}/{})",
                        delayMs, attempts, MAX_ATTEMPTS);
                sleep(delayMs);
            }
        }

        throw AiProviderException.from(lastError);
    }

    private long backoffWithJitter(int retryIndex) {
        return BASE_BACKOFF_MS * (long) Math.pow(2, retryIndex)
                + ThreadLocalRandom.current().nextLong(0, MAX_JITTER_MS);
    }

    private long parseRetryAfter(String retryAfter) {
        if (retryAfter == null || retryAfter.isBlank()) {
            return 30_000L;
        }
        try {
            return Long.parseLong(retryAfter.trim()) * 1000L;
        } catch (NumberFormatException e) {
            /*
             * HTTP-date not parsed; use default.
             */
            return 30_000L;
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Groq retry interrupted", e);
        }
    }
}
