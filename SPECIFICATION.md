# Rate Limiter Specification

1. **Static configuration**

   Limits are defined in `src/main/resources/application.yml` and loaded at
   application startup.

2. **Strict consistency**

   Each request is evaluated atomically in Redis using a Lua script. The
   decision is centralized and consistent across application instances.

3. **Sliding-window algorithm**

   Requests are counted using a Redis-backed sliding window instead of a fixed
   window.

4. **Multiple rate-limit dimensions**

   Limits apply per user ID, from the `X-User-Id` header, and per client IP
   address.

5. **Current limits**

   - User: 5 requests per minute
   - IP: 5 requests per minute

6. **All dimensions must allow the request**

   A request is accepted only when every applicable user and IP limit allows it.

7. **Atomic Redis evaluation**

   User and IP limits are checked in one Redis operation, preventing partial
   updates or quota leakage.

8. **Distributed rate limiting**

   Multiple gateway instances share the same Redis counters.

9. **Fail-closed behavior**

   If Redis is unavailable or times out, the request returns `503 Service
   Unavailable`.

10. **Rejected request behavior**

    When a limit is exceeded, the response returns `429 Too Many Requests` with
    `X-RateLimit-Limit`, `X-RateLimit-Remaining`, and `Retry-After` headers.

11. **Gateway proxy support**

    Requests matching `/api/**` are forwarded to the configured upstream,
    which defaults to `https://httpbin.org`.

12. **Prefix removal**

    `StripPrefix=1` removes `/api` before forwarding:

    ```text
    /api/get -> https://httpbin.org/get
    ```

13. **Excluded paths**

    `/actuator/**` and `/health/**` bypass rate limiting.

14. **Shadow mode support**

    Shadow mode can evaluate and log limit decisions without rejecting requests.

15. **Static identity resolution**

    User identity currently comes from the trusted `X-User-Id` header.
    Authentication integration is required for production use.

16. **Redis deployment constraint**

    The current Lua implementation is designed for a single Redis instance and
    is not Redis Cluster-safe.
