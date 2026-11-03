package com.example.limiter.config;

import com.example.limiter.core.DefaultRateLimitKeyResolver;
import com.example.limiter.core.LimitRuleProvider;
import com.example.limiter.core.RateLimitKeyResolver;
import com.example.limiter.core.StaticLimitRuleProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the pluggable pieces.
 *
 * <p>Both beans are interfaces on purpose. To move limits into a database later,
 * replace {@link #limitRuleProvider} with a provider that reads from it; the
 * filter and the limiter are untouched.
 */
@Configuration(proxyBeanMethods = false)
public class LimiterConfiguration {

    @Bean
    public LimitRuleProvider limitRuleProvider(LimiterProperties properties) {
        return new StaticLimitRuleProvider(properties);
    }

    @Bean
    public RateLimitKeyResolver rateLimitKeyResolver(LimiterProperties properties) {
        return new DefaultRateLimitKeyResolver(properties);
    }
}
