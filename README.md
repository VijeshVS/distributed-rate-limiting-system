# Distributed rate limiter

Sliding-window rate limiting for Spring Cloud Gateway, backed by Redis, with
per-user and per-IP dimensions.

Runs at the edge, decides in one Redis round trip, and returns `429` with a
computed `Retry-After`.

```
client ──▶ Spring Cloud Gateway ──▶ RateLimitFilter ──▶ Redis (one Lua script)
                                        │
                                        ├─ allow ──▶ upstream service
                                        └─ reject ─▶ 429 + Retry-After
```

## Decisions behind this design

| Decision | Choice | Why |
|---|---|---|
| Consistency | Central Redis, atomic | At <1k req/s a local counter saves ~0.3 ms and costs correctness. An abuser bursts through the sync window; the limit stops being a control. |
| Algorithm | Sliding window counter | O(1) memory per key, no 2x boundary spike. See below. |
| Atomicity | One Lua script per request | All dimensions decide together, so a rejection never consumes budget. |
| Clock | `TIME` inside Redis | Ten JVMs with drifting clocks would compute ten different window boundaries. |
| Redis down | Fail-closed (`503`) | The limit is the control. Bounded by a 150 ms timeout so a stalled Redis cannot exhaust the gateway. |
| Config | Static, behind an interface | `LimitRuleProvider` is the seam for a DB-backed provider with hot reload. |

## How the sliding window works

Time is cut into fixed windows of `window` length. A request is measured against
the current window plus the *weighted* remainder of the previous one:

```
estimate = prev * (1 - elapsed) + curr
```

`elapsed` is how far into the current window we are. `estimate` is continuous
across a rollover, and only a new allowed request can raise it — which is what
makes the unblock maths exact enough to put a real number in `Retry-After`
rather than "try again later".

Why not a sliding log? A log stores one entry per request in the window, so
memory scales with `limit × clients`, plus a range trim on every call. The
counter costs two `GET`s. It can estimate slightly high or low, but never
produces the fixed-window artifact where a client gets `2 × limit` across a
boundary.

**Budget is consumed only when every dimension allows.** Otherwise a client
blocked by its IP limit would still drain its user quota on requests it never
got served, and could never recover. `SlidingWindowRateLimiterIT` asserts this.

## Quick start

```bash
docker compose up -d            # Redis with maxmemory-policy=noeviction
./gradlew bootRun               # gateway on :8080
./gradlew test                  # unit + Redis integration tests
```

The example route proxies `/api/**` to `httpbin.org`. To point elsewhere:

```bash
UPSTREAM_URI=http://localhost:9000 ./gradlew bootRun
```

End-to-end check (needs the app running):

```bash
./scripts/smoke.sh              # drives the user limit, asserts 429 + Retry-After
```

## Behaviour

Allowed requests get:

```
X-RateLimit-Limit: 120
X-RateLimit-Remaining: 87
```

Rejected requests get `429` with the same headers plus `Retry-After` (seconds,
rounded up, minimum 1). When the limiter itself cannot decide, the response is
`503` — deliberately distinct from `429`, because one means "you are too fast"
and the other means "we are broken", and they page different people.

`/actuator/**` bypasses the limiter by default so probes do not consume budget.

## Configuration

```yaml
limiter:
  enabled: true
  shadow-mode: false          # evaluate + log, never reject. Roll out with this on.
  redis-timeout: 150ms        # hard bound on the decision round trip

  excluded-paths:
    - /actuator/**
    - /health/**

  limits:
    - id: user-per-minute
      dimension: USER         # identity from X-User-Id
      limit: 120
      window: 1m
    - id: ip-per-minute
      dimension: IP
      limit: 600
      window: 1m

  proxy:
    trust-forwarded-headers: false
    trusted-proxies: []       # required when trusting XFF
```

### Rolling out

Ship with `shadow-mode: true`. `limiter.decisions` is tagged
`outcome=allowed|would-reject|rejected|unavailable`, so you can see who would
have been blocked before anyone is. Turn enforcement on once the `would-reject`
rate looks sane.

### X-Forwarded-For

Off by default, and inert unless `trusted-proxies` is non-empty. That is
deliberate: trusting an unvalidated `X-Forwarded-For` lets a client choose its
own rate-limit key, which is the same as removing the limiter. When enabled, the
resolver walks the header right-to-left and skips trusted hops, which is correct
for edges that *append* rather than overwrite.

## Layout

```
src/main/java/com/example/limiter/
├── core/       rules, decisions, identity resolution  (no Redis, no gateway)
├── redis/      SlidingWindowRateLimiter (script invocation + response parsing)
├── gateway/    RateLimitFilter (GlobalFilter, header/status handling)
└── config/     properties + bean wiring
src/main/resources/lua/sliding_window.lua    the actual algorithm
```

`core` has no framework-specific dependencies beyond `ServerWebExchange`, so the
decision model stays testable on its own.

## Known limits

- **Not Redis-Cluster safe.** The script builds keys from Redis' clock, so it
  touches keys that span hash slots. Correct for a single Redis, which is the
  right answer at this scale. Horizontal scale-out means sharding by identity
  (the `{user:...}` hash tag already groups a client's keys) and evaluating
  dimensions in separate calls.
- **Redis 7+ required.** Earlier versions replicated scripts verbatim and reject
  `TIME` as non-deterministic.
- **Counter keys must not be evicted.** `allkeys-lru` under memory pressure would
  silently reset limits to zero — a bypass. `docker-compose.yml` pins
  `noeviction`.
- **`X-User-Id` is trusted as-is.** There is no authentication here. Move to a
  JWT subject by replacing `RateLimitKeyResolver` before this fronts anything
  untrusted.
- **Actuator health goes `503` when Redis is down**, because the Redis health
  indicator is DOWN. If you use the aggregate for Kubernetes probes, use the
  `liveness`/`readiness` groups so a Redis blip does not restart the pods.

## Next steps, in the order I would do them

1. **Run in shadow mode against real traffic** and set the limits from data, not
   guesses. Everything else is premature until this is done.
2. **Replace the static provider** with a DB-backed one behind `LimitRuleProvider`.
3. **Add the auth integration** — resolve `USER` from the verified token subject.
4. **Add per-route rules** by turning the filter into a `GatewayFilterFactory`
   and passing the route id to the provider.
5. **Dashboards** on `limiter.decisions` and `limiter.rejections{rule}` before
   enforcement, so the first 429 storm is visible rather than reported.
