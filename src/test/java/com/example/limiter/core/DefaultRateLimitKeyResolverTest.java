package com.example.limiter.core;

import com.example.limiter.config.LimiterProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import java.net.InetSocketAddress;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DefaultRateLimitKeyResolverTest {

    private static MockServerWebExchange exchange(String peer, String forwardedFor) {
        MockServerHttpRequest.BaseBuilder<?> builder = MockServerHttpRequest.get("/")
                .remoteAddress(new InetSocketAddress(peer, 54321));
        if (forwardedFor != null) {
            builder.header("X-Forwarded-For", forwardedFor);
        }
        return MockServerWebExchange.from(builder.build());
    }

    private static LimiterProperties properties(boolean trustForwarded, List<String> trusted) {
        LimiterProperties properties = new LimiterProperties();
        properties.getProxy().setTrustForwardedHeaders(trustForwarded);
        properties.getProxy().setTrustedProxies(trusted);
        return properties;
    }

    @Test
    void usesSocketAddressWhenForwardingHeadersAreNotTrusted() {
        var resolver = new DefaultRateLimitKeyResolver(properties(false, List.of()));

        var key = resolver.resolve(
                LimitDimension.IP,
                exchange("203.0.113.7", "6.6.6.6, 203.0.113.7"));

        assertThat(key).contains("rl:{ip:203.0.113.7}");
    }

    @Test
    void ignoresForwardingHeadersWhenTrustedProxiesIsEmpty() {
        // Trusting XFF without pinning the proxies is worse than ignoring it:
        // the client chooses its own bucket.
        var resolver = new DefaultRateLimitKeyResolver(properties(true, List.of()));

        var key = resolver.resolve(LimitDimension.IP, exchange("203.0.113.7", "6.6.6.6"));

        assertThat(key).contains("rl:{ip:203.0.113.7}");
    }

    @Test
    void ignoresForwardingHeadersFromAnUntrustedPeer() {
        var resolver = new DefaultRateLimitKeyResolver(properties(true, List.of("10.0.0.5")));

        var key = resolver.resolve(LimitDimension.IP, exchange("198.51.100.9", "6.6.6.6"));

        assertThat(key).contains("rl:{ip:198.51.100.9}");
    }

    @Test
    void takesRightmostUntrustedHopBehindATrustedProxy() {
        var resolver = new DefaultRateLimitKeyResolver(properties(true, List.of("10.0.0.5", "10.0.0.9")));

        // Spoofed value, injected by the client, then our edge appended the real
        // hop. Reading left-to-right would hand the client control of the key.
        var key = resolver.resolve(
                LimitDimension.IP,
                exchange("10.0.0.5", "6.6.6.6, 203.0.113.7, 10.0.0.9"));

        assertThat(key).contains("rl:{ip:203.0.113.7}");
    }

    @Test
    void readsAndSanitisesTheUserHeader() {
        var resolver = new DefaultRateLimitKeyResolver(properties(false, List.of()));
        var exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/").header(DefaultRateLimitKeyResolver.USER_HEADER, "ali{ce}\n"));

        var key = resolver.resolve(LimitDimension.USER, exchange);

        // Braces would truncate the Redis Cluster hash tag; whitespace and
        // control characters would corrupt keys and log lines.
        assertThat(key).contains("rl:{user:alice}");
    }

    @Test
    void returnsEmptyWhenTheUserHeaderIsMissing() {
        var resolver = new DefaultRateLimitKeyResolver(properties(false, List.of()));

        assertThat(resolver.resolve(LimitDimension.USER, exchange("203.0.113.7", null))).isEmpty();
    }
}
