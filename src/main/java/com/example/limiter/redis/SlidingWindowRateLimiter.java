package com.example.limiter.redis;

import com.example.limiter.core.Decision;
import com.example.limiter.core.LimitRule;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Evaluates every applicable rule for a request in a single Redis round trip.
 *
 * <p>One script call rather than one call per dimension matters: the decision is
 * all-or-nothing, and splitting it would open a window where dimension A has
 * been decremented but dimension B rejects, leaking budget on A.
 *
 * <p>The script is loaded by SHA and sent in full only when Redis answers
 * NOSCRIPT, which Spring Data Redis handles for us. At 1k req/s that keeps the
 * per-request payload at a few dozen bytes instead of ~2 KB of Lua.
 */
@Component
public class SlidingWindowRateLimiter {

    @SuppressWarnings("unchecked")
    private static final RedisScript<List<Long>> SLIDING_WINDOW =
            (RedisScript<List<Long>>) (RedisScript<?>) RedisScript.of(
                    new ClassPathResource("lua/sliding_window.lua"), List.class);

    /** How long to tell a client to wait when we cannot reach the decision engine. */
    private static final Duration UNAVAILABLE_RETRY_AFTER = Duration.ofSeconds(1);

    private final ReactiveStringRedisTemplate redis;

    public SlidingWindowRateLimiter(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    /** One rule applied to one resolved identity. */
    public record Attempt(LimitRule rule, String key) {
    }

    public Mono<Decision> check(List<Attempt> attempts) {
        if (attempts.isEmpty()) {
            return Mono.just(Decision.allow(List.of()));
        }

        List<String> args = new ArrayList<>(1 + attempts.size() * 3);
        args.add(Integer.toString(attempts.size()));
        for (Attempt attempt : attempts) {
            args.add(attempt.key());
            args.add(Long.toString(attempt.rule().limit()));
            args.add(Long.toString(attempt.rule().windowMillis()));
        }

        return redis.execute(SLIDING_WINDOW, List.<String>of(), args)
                .next()
                .map(result -> toDecision(attempts, result))
                .defaultIfEmpty(Decision.unavailable(UNAVAILABLE_RETRY_AFTER));
    }

    private static Decision toDecision(List<Attempt> attempts, List<Long> result) {
        int expected = 3 + attempts.size() * 3;
        if (result == null || result.size() < expected) {
            throw new IllegalStateException("limiter script returned " + (result == null ? "null" : result.size())
                    + " values, expected " + expected);
        }

        boolean allowed = result.get(0) == 1L;
        Duration retryAfter = Duration.ofMillis(result.get(1));

        List<Decision.DimensionResult> dimensions = new ArrayList<>(attempts.size());
        for (int i = 0; i < attempts.size(); i++) {
            int base = 3 + i * 3;
            Attempt attempt = attempts.get(i);
            dimensions.add(new Decision.DimensionResult(
                    attempt.rule().id(),
                    attempt.rule().dimension(),
                    result.get(base) == 1L,
                    result.get(base + 2),
                    result.get(base + 1)));
        }

        return allowed
                ? Decision.allow(dimensions)
                : Decision.reject(retryAfter, dimensions);
    }
}
