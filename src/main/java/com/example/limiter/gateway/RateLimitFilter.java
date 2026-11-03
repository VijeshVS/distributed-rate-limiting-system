package com.example.limiter.gateway;

import com.example.limiter.config.LimiterProperties;
import com.example.limiter.core.Decision;
import com.example.limiter.core.LimitRule;
import com.example.limiter.core.LimitRuleProvider;
import com.example.limiter.core.RateLimitKeyResolver;
import com.example.limiter.redis.SlidingWindowRateLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Enforces the configured limits on every routed request.
 *
 * <p>Runs as a {@link GlobalFilter} so a single configuration governs all
 * Gateway routes.
 */
@Component
public class RateLimitFilter implements GlobalFilter, Ordered {

    /**
     * Early enough to shed load before any routing work, late enough to sit
     * after filters that populate identity. Raise this past your authentication
     * filter's order once one exists, or a user rule will never resolve.
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 100;

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private static final String HEADER_LIMIT = "X-RateLimit-Limit";
    private static final String HEADER_REMAINING = "X-RateLimit-Remaining";

    private static final Duration UNAVAILABLE_RETRY_AFTER = Duration.ofSeconds(1);

    private final LimiterProperties properties;
    private final LimitRuleProvider ruleProvider;
    private final RateLimitKeyResolver keyResolver;
    private final SlidingWindowRateLimiter limiter;
    private final MeterRegistry meterRegistry;
    private final List<PathPattern> excludedPaths;

    public RateLimitFilter(
            LimiterProperties properties,
            LimitRuleProvider ruleProvider,
            RateLimitKeyResolver keyResolver,
            SlidingWindowRateLimiter limiter,
            MeterRegistry meterRegistry) {
        this.properties = properties;
        this.ruleProvider = ruleProvider;
        this.keyResolver = keyResolver;
        this.limiter = limiter;
        this.meterRegistry = meterRegistry;

        PathPatternParser parser = PathPatternParser.defaultInstance;
        this.excludedPaths = properties.getExcludedPaths().stream()
                .map(parser::parse)
                .toList();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!properties.isEnabled() || isExcluded(exchange)) {
            return chain.filter(exchange);
        }

        List<LimitRule> rules = ruleProvider.rulesFor(exchange);
        if (rules.isEmpty()) {
            return chain.filter(exchange);
        }

        List<SlidingWindowRateLimiter.Attempt> attempts = new ArrayList<>(rules.size());
        for (LimitRule rule : rules) {
            // A dimension we cannot identify is skipped, not pooled under a
            // shared key: one bucket for all anonymous traffic would let a
            // single client exhaust everyone's budget.
            keyResolver.resolve(rule.dimension(), exchange)
                    .ifPresent(key -> attempts.add(new SlidingWindowRateLimiter.Attempt(rule, key)));
        }
        return limiter.check(attempts)
                .timeout(properties.getRedisTimeout())
                // Fail-closed: an undecidable request is not forwarded. The
                // bounded timeout above keeps a stalled Redis from turning into
                // resource exhaustion on the gateway itself.
                .onErrorResume(error -> {
                    log.error("rate limiter unavailable for {} {} - applying fail-closed policy",
                            exchange.getRequest().getMethod(),
                            exchange.getRequest().getPath(), error);
                    return Mono.just(Decision.unavailable(UNAVAILABLE_RETRY_AFTER));
                })
                .flatMap(decision -> apply(decision, exchange, chain));
    }

    private Mono<Void> apply(Decision decision, ServerWebExchange exchange, GatewayFilterChain chain) {
        switch (decision.outcome()) {
            case ALLOW -> {
                count("allowed");
                writeLimitHeaders(exchange, decision);
                return chain.filter(exchange);
            }
            case REJECT -> {
                if (properties.isShadowMode()) {
                    count("would-reject");
                    log.info("shadow: would have rejected {} {} (retry after {}ms) {}",
                            exchange.getRequest().getMethod(),
                            exchange.getRequest().getPath(),
                            decision.retryAfter().toMillis(),
                            decision.dimensions());
                    return chain.filter(exchange);
                }
                count("rejected");
                recordTrippedRule(decision);
                return reject(exchange, HttpStatus.TOO_MANY_REQUESTS, decision.retryAfter(), decision);
            }
            case UNAVAILABLE -> {
                if (properties.isShadowMode()) {
                    count("unavailable");
                    log.warn("shadow: limiter unavailable, forwarding anyway");
                    return chain.filter(exchange);
                }
                count("unavailable");
                return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, decision.retryAfter(), decision);
            }
        }
        throw new IllegalStateException("unhandled outcome " + decision.outcome());
    }

    private Mono<Void> reject(
            ServerWebExchange exchange, HttpStatus status, Duration retryAfter, Decision decision) {

        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        writeLimitHeaders(exchange, decision);

        // Retry-After is whole seconds per RFC 9110, and 0 would invite an
        // immediate retry, so round up with a floor of one second.
        long seconds = Math.max(1, (retryAfter.toMillis() + 999) / 1000);
        response.getHeaders().set(HttpHeaders.RETRY_AFTER, Long.toString(seconds));

        return response.setComplete();
    }

    private void writeLimitHeaders(ServerWebExchange exchange, Decision decision) {
        decision.mostRestrictive().ifPresent(dimension -> {
            HttpHeaders headers = exchange.getResponse().getHeaders();
            headers.set(HEADER_LIMIT, Long.toString(dimension.limit()));
            headers.set(HEADER_REMAINING, Long.toString(dimension.remaining()));
        });
    }

    private void count(String outcome) {
        meterRegistry.counter("limiter.decisions", "outcome", outcome).increment();
    }

    private void recordTrippedRule(Decision decision) {
        decision.dimensions().stream()
                .filter(dimension -> !dimension.allowed())
                .forEach(dimension -> meterRegistry
                        .counter("limiter.rejections", "rule", dimension.ruleId())
                        .increment());
    }

    private boolean isExcluded(ServerWebExchange exchange) {
        if (excludedPaths.isEmpty()) {
            return false;
        }
        var path = exchange.getRequest().getPath().pathWithinApplication();
        return excludedPaths.stream().anyMatch(pattern -> pattern.matches(path));
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
