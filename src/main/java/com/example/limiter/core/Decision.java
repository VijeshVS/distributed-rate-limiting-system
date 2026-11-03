package com.example.limiter.core;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The outcome of evaluating every applicable limit rule for one request.
 *
 * <p>{@link Outcome#UNAVAILABLE} is distinct from {@link Outcome#REJECT} on
 * purpose: the caller could not be evaluated, which is an infrastructure
 * problem, not a client misbehaving. They map to different HTTP statuses.
 */
public record Decision(Outcome outcome, Duration retryAfter, List<DimensionResult> dimensions) {

    public enum Outcome {
        /** Every applicable limit allowed the request; budget was consumed. */
        ALLOW,
        /** At least one limit is exhausted; no budget was consumed on any dimension. */
        REJECT,
        /** The limiter could not make a decision (e.g. Redis unreachable). */
        UNAVAILABLE
    }

    /** Per-dimension detail, used for response headers and debugging. */
    public record DimensionResult(
            String ruleId,
            LimitDimension dimension,
            boolean allowed,
            long limit,
            long remaining) {
    }

    public Decision {
        dimensions = List.copyOf(dimensions);
    }

    public static Decision allow(List<DimensionResult> dimensions) {
        return new Decision(Outcome.ALLOW, Duration.ZERO, dimensions);
    }

    public static Decision reject(Duration retryAfter, List<DimensionResult> dimensions) {
        return new Decision(Outcome.REJECT, retryAfter, dimensions);
    }

    public static Decision unavailable(Duration retryAfter) {
        return new Decision(Outcome.UNAVAILABLE, retryAfter, List.of());
    }

    public boolean allowed() {
        return outcome == Outcome.ALLOW;
    }

    /**
     * The dimension with the least headroom, which is the one worth reporting
     * to the client. Ties resolve by declaration order for stable output.
     */
    public Optional<DimensionResult> mostRestrictive() {
        return dimensions.stream()
                .min(Comparator.comparingLong(DimensionResult::remaining));
    }
}
