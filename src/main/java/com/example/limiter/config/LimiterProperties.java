package com.example.limiter.config;

import com.example.limiter.core.LimitDimension;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for the limiter.
 *
 * <p>Backed by {@code limiter.*} in {@code application.yml}. Deliberately a
 * JavaBean rather than a record: every field is initialised, so a missing block
 * in the YAML leaves a sane value instead of a null that fails at first request.
 */
@ConfigurationProperties(prefix = "limiter")
public class LimiterProperties {

    /** Master switch. When false the gateway forwards traffic untouched. */
    private boolean enabled = true;

    /**
     * Evaluate and log decisions but never reject. Use this to size limits
     * against real traffic before enforcing them.
     */
    private boolean shadowMode = false;

    /** Rules applied to every request, in declaration order. */
    private List<LimitSpec> limits = new ArrayList<>();

    /** Ant-style paths that bypass the limiter entirely (health checks, etc.). */
    private List<String> excludedPaths = new ArrayList<>(List.of("/actuator/**"));

    /**
     * Hard upper bound on the Redis round trip. On expiry the decision becomes
     * {@code UNAVAILABLE}, which under fail-closed means a 503. Without this a
     * stalled Redis would hang every request instead of shedding load.
     */
    private Duration redisTimeout = Duration.ofMillis(150);

    private Proxy proxy = new Proxy();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isShadowMode() {
        return shadowMode;
    }

    public void setShadowMode(boolean shadowMode) {
        this.shadowMode = shadowMode;
    }

    public List<LimitSpec> getLimits() {
        return limits;
    }

    public void setLimits(List<LimitSpec> limits) {
        this.limits = limits;
    }

    public List<String> getExcludedPaths() {
        return excludedPaths;
    }

    public void setExcludedPaths(List<String> excludedPaths) {
        this.excludedPaths = excludedPaths;
    }

    public Duration getRedisTimeout() {
        return redisTimeout;
    }

    public void setRedisTimeout(Duration redisTimeout) {
        this.redisTimeout = redisTimeout;
    }

    public Proxy getProxy() {
        return proxy;
    }

    public void setProxy(Proxy proxy) {
        this.proxy = proxy;
    }

    public static class LimitSpec {
        private String id;
        private LimitDimension dimension;
        private long limit;
        private Duration window;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public LimitDimension getDimension() {
            return dimension;
        }

        public void setDimension(LimitDimension dimension) {
            this.dimension = dimension;
        }

        public long getLimit() {
            return limit;
        }

        public void setLimit(long limit) {
            this.limit = limit;
        }

        public Duration getWindow() {
            return window;
        }

        public void setWindow(Duration window) {
            this.window = window;
        }
    }

    public static class Proxy {
        /**
         * Honour {@code X-Forwarded-For}. Only enable when the gateway sits
         * behind a proxy you control.
         */
        private boolean trustForwardedHeaders = false;

        /**
         * When {@link #trustForwardedHeaders} is on, XFF is only honoured if the
         * socket peer is in this list. Empty means "trust nothing", which is the
         * safe default -- trusting an unvalidated XFF lets any client choose its
         * own rate-limit key and evade the limit entirely.
         */
        private List<String> trustedProxies = new ArrayList<>();

        public boolean isTrustForwardedHeaders() {
            return trustForwardedHeaders;
        }

        public void setTrustForwardedHeaders(boolean trustForwardedHeaders) {
            this.trustForwardedHeaders = trustForwardedHeaders;
        }

        public List<String> getTrustedProxies() {
            return trustedProxies;
        }

        public void setTrustedProxies(List<String> trustedProxies) {
            this.trustedProxies = trustedProxies;
        }
    }
}
