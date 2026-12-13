package com.myproject.S2dcms.Service;

import com.myproject.S2dcms.Exception.AiProviderException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Builds the prompts for the three AI complaint features and delegates the actual provider call to
 * {@link GroqChatClient}.
 *
 * <p>The provider call is deliberately kept in a separate bean so Resilience4j's
 * {@link io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker} on
 * {@link GroqChatClient#chat(String, String)} is applied by the Spring proxy. Annotating a private
 * method here (or calling it on {@code this}) would bypass the proxy.
 */
@Service
public class AIComplaintService {

    private static final Logger logger = LoggerFactory.getLogger(AIComplaintService.class);

    private final GroqChatClient groqChatClient;

    public AIComplaintService(GroqChatClient groqChatClient) {
        this.groqChatClient = groqChatClient;
    }

    public String summarizeComplaint(String complaintText) {
        try {
            logger.info("Starting AI complaint summarization");
            String systemPrompt = "You are a helpful assistant that summarizes student complaints. " +
                    "Extract and present the key points as bullet points (max 3-4 points), keep it very brief. " +
                    "Focus on the main issue, any specific details, and the desired outcome.";

            String userPrompt = "Please summarize this complaint:\n\n" + complaintText;

            String result = groqChatClient.chat(systemPrompt, userPrompt);
            logger.info("AI complaint summarization completed successfully");
            return result;
        } catch (AiProviderException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Unexpected failure while generating an AI summary", e);
            throw AiProviderException.from(e);
        }
    }

    public String suggestReply(String complaintText) {
        try {
            logger.info("Starting AI reply suggestion");
            String systemPrompt = "You are a helpful assistant that suggests professional responses " +
                    "to student complaints. Provide a polite, empathetic, and constructive response " +
                    "that addresses the student's concerns. Keep it very short (1 paragraph only), " +
                    "no letter format, no placeholders like [Your Name], just the actual response text. " +
                    "If the issue requires meeting a consultant or head of course, let them know the department will reach out to them and look into the problem.";

            String userPrompt = "Please suggest a professional reply to this complaint:\n\n" + complaintText;

            String result = groqChatClient.chat(systemPrompt, userPrompt);
            logger.info("AI reply suggestion completed successfully");
            return result;
        } catch (AiProviderException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Unexpected failure while generating an AI reply suggestion", e);
            throw AiProviderException.from(e);
        }
    }

    public String writeComplaint(String situation) {
        try {
            logger.info("Starting AI complaint writing for situation: {}", situation);
            String systemPrompt = "You are a helpful assistant that helps students write complaints. " +
                    "Based on the student's described situation, provide a response in this exact format:\n" +
                    "TITLE: [a short, meaningful title for the complaint - max 10 words]\n" +
                    "CONTENT: [a concise, direct complaint that clearly states the issue - 1-2 paragraphs max, no letter format]. " +
                    "Use placeholders like [Course Name] and [Year] for course-specific information instead of guessing. " +
                    "Do not use placeholders like [Your Name] or other personal information.";

            String userPrompt = "Write a complaint about this situation:\n\n" + situation;

            String result = groqChatClient.chat(systemPrompt, userPrompt);
            logger.info("AI complaint writing completed successfully");
            return result;
        } catch (AiProviderException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Unexpected failure while generating an AI complaint", e);
            throw AiProviderException.from(e);
        }
    }
}
