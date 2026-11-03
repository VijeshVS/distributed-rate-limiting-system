package com.example.limiter.core;

import com.example.limiter.config.LimiterProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.ServerWebExchange;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Default identity resolution.
 *
 * <p>User identity comes from a header (the gateway does not authenticate).
 * Swap this bean for one that reads a JWT subject once auth is in place.
 *
 * <p>IP identity prefers the socket peer. Forwarding headers are only consulted
 * when explicitly trusted, because an unvalidated X-Forwarded-For lets a client
 * choose its own rate-limit key -- i.e. turn the limiter off.
 */
public class DefaultRateLimitKeyResolver implements RateLimitKeyResolver {

    /** Header carrying the authenticated user or tenant. */
    public static final String USER_HEADER = "X-User-Id";

    // Spring Framework 7 dropped the X_FORWARDED_* constants from HttpHeaders.
    private static final String X_FORWARDED_FOR = "X-Forwarded-For";

    private static final Logger log = LoggerFactory.getLogger(DefaultRateLimitKeyResolver.class);
    private static final int MAX_VALUE_LENGTH = 128;

    private final LimiterProperties.Proxy proxyConfig;

    public DefaultRateLimitKeyResolver(LimiterProperties properties) {
        this.proxyConfig = properties.getProxy();

        if (proxyConfig.isTrustForwardedHeaders() && proxyConfig.getTrustedProxies().isEmpty()) {
            log.warn("limiter.proxy.trust-forwarded-headers is enabled but trusted-proxies is empty; "
                    + "X-Forwarded-For will be IGNORED and socket addresses used instead");
        }
    }

    @Override
    public Optional<String> resolve(LimitDimension dimension, ServerWebExchange exchange) {
        return switch (dimension) {
            case USER -> resolveUser(exchange);
            case IP -> resolveIp(exchange);
        };
    }

    private Optional<String> resolveUser(ServerWebExchange exchange) {
        String value = exchange.getRequest().getHeaders().getFirst(USER_HEADER);
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(redisKey(LimitDimension.USER, value));
    }

    private Optional<String> resolveIp(ServerWebExchange exchange) {
        String address = clientAddress(exchange);
        if (address == null) {
            return Optional.empty();
        }
        return Optional.of(redisKey(LimitDimension.IP, address));
    }

    private String clientAddress(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        if (remote == null) {
            return null;
        }
        String peer = hostAddress(remote);

        if (!proxyConfig.isTrustForwardedHeaders() || proxyConfig.getTrustedProxies().isEmpty()) {
            return peer;
        }
        if (!proxyConfig.getTrustedProxies().contains(peer)) {
            // The immediate peer is not one of ours, so its headers prove nothing.
            return peer;
        }

        List<String> forwarded = exchange.getRequest().getHeaders().get(X_FORWARDED_FOR);
        if (forwarded == null || forwarded.isEmpty()) {
            return peer;
        }

        // Walk right-to-left, skipping hops we trust. Rightmost-first is what
        // makes this correct when the edge *appends* to XFF rather than
        // overwriting it: everything to the left of the last trusted hop is
        // client-supplied and therefore spoofable.
        for (String header : forwarded) {
            String[] hops = header.split(",");
            for (int i = hops.length - 1; i >= 0; i--) {
                String hop = hops[i].trim();
                if (hop.isEmpty()) {
                    continue;
                }
                if (!proxyConfig.getTrustedProxies().contains(hop)) {
                    return hop.toLowerCase(Locale.ROOT);
                }
            }
        }
        return peer;
    }

    private static String hostAddress(InetSocketAddress address) {
        // getHostAddress() drops the ":port" that getHostString() keeps for IPv4.
        return address.getAddress().getHostAddress().toLowerCase(Locale.ROOT);
    }

    /**
     * Builds {@code rl:{namespace:value}}. The braces are a Redis Cluster hash
     * tag: every key derived from one identity then lives in the same slot, so
     * a future per-shard split stays trivial.
     */
    private static String redisKey(LimitDimension dimension, String rawValue) {
        StringBuilder sanitised = new StringBuilder(Math.min(rawValue.length(), MAX_VALUE_LENGTH));
        for (int i = 0; i < rawValue.length() && sanitised.length() < MAX_VALUE_LENGTH; i++) {
            char c = rawValue.charAt(i);
            // Braces would terminate the hash tag early; control characters
            // would corrupt keys and log lines.
            if (c == '{' || c == '}' || Character.isISOControl(c) || Character.isWhitespace(c)) {
                continue;
            }
            sanitised.append(c);
        }
        return "rl:{" + dimension.keyNamespace() + ":" + sanitised + "}";
    }
}
