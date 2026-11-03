package com.example.limiter.core;

import java.time.Duration;

/**
 * A single configured limit: "at most {@code limit} requests per {@code window}".
 *
 * @param id        stable identifier, used in logs, metrics and response headers
 * @param dimension which identity the limit is keyed on
 * @param limit     maximum requests allowed per window; must be positive
 * @param window    window length; must be positive
 */
public record LimitRule(String id, LimitDimension dimension, long limit, Duration window) {

    public LimitRule {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("limit rule id must not be blank");
        }
        if (dimension == null) {
            throw new IllegalArgumentException("limit rule '" + id + "' must declare a dimension");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit rule '" + id + "' must have limit > 0, got " + limit);
        }
        if (window == null || window.isZero() || window.isNegative()) {
            throw new IllegalArgumentException("limit rule '" + id + "' must have a positive window");
        }
    }

    public long windowMillis() {
        return window.toMillis();
    }
}
