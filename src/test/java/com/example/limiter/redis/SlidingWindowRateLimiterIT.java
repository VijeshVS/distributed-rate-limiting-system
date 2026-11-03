package com.example.limiter.redis;

import com.example.limiter.core.Decision;
import com.example.limiter.core.LimitDimension;
import com.example.limiter.core.LimitRule;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises the real Lua script against a real Redis. The arithmetic in that
 * script is the whole correctness story here, so mocking it out would test
 * nothing worth testing.
 */
@Testcontainers(disabledWithoutDocker = true)
class SlidingWindowRateLimiterIT {

    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static SlidingWindowRateLimiter limiter;

    @BeforeAll
    static void setUp() {
        connectionFactory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getFirstMappedPort());
        connectionFactory.afterPropertiesSet();
        limiter = new SlidingWindowRateLimiter(new ReactiveStringRedisTemplate(connectionFactory));
    }

    @AfterAll
    static void tearDown() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    private static String uniqueKey() {
        return "rl:{test:" + UUID.randomUUID() + "}";
    }

    @Test
    void allowsExactlyTheLimitThenRejects() {
        LimitRule rule = new LimitRule("unit", LimitDimension.USER, 3, Duration.ofMinutes(1));
        List<SlidingWindowRateLimiter.Attempt> attempts =
                List.of(new SlidingWindowRateLimiter.Attempt(rule, uniqueKey()));

        for (int i = 0; i < 3; i++) {
            Decision decision = limiter.check(attempts).block();
            assertThat(decision).isNotNull();
            assertThat(decision.outcome())
                    .as("request %d of 3", i + 1)
                    .isEqualTo(Decision.Outcome.ALLOW);
        }

        Decision rejected = limiter.check(attempts).block();
        assertThat(rejected).isNotNull();
        assertThat(rejected.outcome()).isEqualTo(Decision.Outcome.REJECT);
        assertThat(rejected.retryAfter()).isPositive();
        // Worst case is "finish this window, then decay through the next one".
        assertThat(rejected.retryAfter()).isLessThanOrEqualTo(Duration.ofMinutes(2));
        assertThat(rejected.dimensions()).singleElement().satisfies(dimension -> {
            assertThat(dimension.allowed()).isFalse();
            assertThat(dimension.limit()).isEqualTo(3);
            assertThat(dimension.remaining()).isZero();
        });
    }

    @Test
    void rejectionOnOneDimensionDoesNotConsumeTheOther() {
        String userKey = uniqueKey();
        String ipKey = uniqueKey();

        LimitRule userRule = new LimitRule("user", LimitDimension.USER, 10, Duration.ofMinutes(1));
        LimitRule ipRule = new LimitRule("ip", LimitDimension.IP, 2, Duration.ofMinutes(1));

        List<SlidingWindowRateLimiter.Attempt> both = List.of(
                new SlidingWindowRateLimiter.Attempt(userRule, userKey),
                new SlidingWindowRateLimiter.Attempt(ipRule, ipKey));

        assertThat(limiter.check(both).block().outcome()).isEqualTo(Decision.Outcome.ALLOW);
        assertThat(limiter.check(both).block().outcome()).isEqualTo(Decision.Outcome.ALLOW);

        Decision third = limiter.check(both).block();
        assertThat(third).isNotNull();
        assertThat(third.outcome()).isEqualTo(Decision.Outcome.REJECT);

        // The IP rule tripped, so the user's budget must be untouched. If the
        // script had incremented before deciding, only 7 would remain here and
        // a client blocked by IP would silently drain its user quota.
        Decision userOnly = limiter.check(
                List.of(new SlidingWindowRateLimiter.Attempt(userRule, userKey))).block();
        assertThat(userOnly).isNotNull();
        assertThat(userOnly.outcome()).isEqualTo(Decision.Outcome.ALLOW);
        assertThat(userOnly.dimensions()).singleElement()
                .extracting(Decision.DimensionResult::remaining)
                .isEqualTo(7L);
    }

    @Test
    void separateIdentitiesGetSeparateBudgets() {
        LimitRule rule = new LimitRule("unit", LimitDimension.USER, 1, Duration.ofMinutes(1));

        SlidingWindowRateLimiter.Attempt first =
                new SlidingWindowRateLimiter.Attempt(rule, uniqueKey());
        SlidingWindowRateLimiter.Attempt second =
                new SlidingWindowRateLimiter.Attempt(rule, uniqueKey());

        assertThat(limiter.check(List.of(first)).block().outcome()).isEqualTo(Decision.Outcome.ALLOW);
        assertThat(limiter.check(List.of(first)).block().outcome()).isEqualTo(Decision.Outcome.REJECT);
        assertThat(limiter.check(List.of(second)).block().outcome()).isEqualTo(Decision.Outcome.ALLOW);
    }

    @Test
    void noAttemptsIsAllowedWithoutTouchingRedis() {
        Decision decision = limiter.check(List.of()).block();
        assertThat(decision).isNotNull();
        assertThat(decision.outcome()).isEqualTo(Decision.Outcome.ALLOW);
    }
}
