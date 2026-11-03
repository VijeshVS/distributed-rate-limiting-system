package com.example.limiter.core;

import org.springframework.web.server.ServerWebExchange;

import java.util.List;

/**
 * Supplies the rules that apply to a request.
 *
 * <p>The only implementation for now reads static configuration. This interface
 * is the seam for a later database-backed provider with hot reload: swap the
 * bean, nothing else changes.
 */
public interface LimitRuleProvider {

    List<LimitRule> rulesFor(ServerWebExchange exchange);
}
