package com.example.limiter.core;

/**
 * The identity dimension a limit is keyed on.
 *
 * <p>Each dimension gets its own key namespace in Redis, so the same string
 * value under two dimensions never collides.
 */
public enum LimitDimension {

    /** Authenticated user or tenant, resolved from the request's identity. */
    USER("user"),

    /** Source IP address, resolved from the socket or trusted forwarding headers. */
    IP("ip");

    private final String keyNamespace;

    LimitDimension(String keyNamespace) {
        this.keyNamespace = keyNamespace;
    }

    public String keyNamespace() {
        return keyNamespace;
    }
}
