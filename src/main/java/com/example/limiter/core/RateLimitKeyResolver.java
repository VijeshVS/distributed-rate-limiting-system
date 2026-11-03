package com.example.limiter.core;

import org.springframework.web.server.ServerWebExchange;

import java.util.Optional;

/**
 * Turns a request into the identity value for a given dimension.
 *
 * <p>Returns empty when the dimension cannot be determined (no identity header,
 * no peer address). The caller then skips that rule rather than inventing a
 * shared key, which would make every anonymous client fight over one bucket.
 */
public interface RateLimitKeyResolver {

    Optional<String> resolve(LimitDimension dimension, ServerWebExchange exchange);
}
