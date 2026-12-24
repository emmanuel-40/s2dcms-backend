package com.myproject.S2dcms.Service;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the broad per-IP throttle filter for /api requests, ordered
 * before the Spring Security filter chain so even security-rejected requests
 * count toward the throttle.
 */
@Configuration
public class GeneralThrottleFilterConfig {

    @Bean
    public GeneralThrottleFilter generalThrottleFilter(QuotaService quotaService) {
        return new GeneralThrottleFilter(quotaService);
    }

    @Bean
    public FilterRegistrationBean<GeneralThrottleFilter> generalThrottleFilterRegistration(GeneralThrottleFilter filter) {
        FilterRegistrationBean<GeneralThrottleFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(-200); // before Spring Security (-100)
        registration.addUrlPatterns("/api/*");
        registration.setName("generalThrottleFilter");
        return registration;
    }
}
