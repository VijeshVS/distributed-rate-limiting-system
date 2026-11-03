package com.example.limiter.core;

import com.example.limiter.config.LimiterProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.server.ServerWebExchange;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Rules read once from configuration at startup.
 *
 * <p>Validates aggressively here rather than at request time: a typo in a limit
 * should fail the deploy, not silently disable protection in production.
 */
public class StaticLimitRuleProvider implements LimitRuleProvider {

    private static final Logger log = LoggerFactory.getLogger(StaticLimitRuleProvider.class);

    private final List<LimitRule> rules;

    public StaticLimitRuleProvider(LimiterProperties properties) {
        Map<String, LimitRule> byId = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();

        for (LimiterProperties.LimitSpec spec : properties.getLimits()) {
            LimitRule rule = new LimitRule(spec.getId(), spec.getDimension(), spec.getLimit(), spec.getWindow());
            if (!seen.add(rule.id())) {
                throw new IllegalStateException("duplicate limit rule id '" + rule.id() + "'");
            }
            byId.put(rule.id(), rule);
        }

        this.rules = List.copyOf(byId.values());
        log.info("loaded {} rate limit rule(s): {}", rules.size(), rules);
    }

    @Override
    public List<LimitRule> rulesFor(ServerWebExchange exchange) {
        return rules;
    }
}
