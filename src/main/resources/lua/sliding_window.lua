--[[
  Sliding-window counter rate limiter.

  Window model
  ------------
  Time is divided into fixed windows of `windowMs`. For a request at `now` we
  look at the current window [windowStart, windowStart + windowMs) and the one
  before it. The previous window's count is weighted by the fraction of it that
  still overlaps the trailing `windowMs` interval ending at `now`:

      estimate = prev * (1 - elapsed) + curr

  This is continuous across a window rollover: as elapsed -> 1 the `prev` term
  vanishes, and at the boundary `curr` becomes the new `prev` with weight 1. So
  `estimate` never jumps, and the only thing that can raise it is a new allowed
  request incrementing `curr`. That property is what makes the unblock maths
  below well defined.

  A sliding *log* would be exact but costs one entry per request in the window
  (memory ~ limit x clients) plus a range-trim on every call. The counter is
  O(1) memory per (client, window): two GETs. It can estimate slightly high or
  low, but it never produces the 2x boundary spike of a plain fixed window.

  ARGV layout
  -----------
      ARGV[1]   = N, number of rules
      then N triples: key, limit, windowMs

  Keys are built inside the script from Redis' own clock, which is why they are
  passed via ARGV instead of KEYS. That is deliberate: it is what stops ten
  JVMs with drifting clocks from computing ten different window boundaries and
  leaking the limit. The cost is that this script is not Redis-Cluster-safe as
  written (the keys it touches span hash slots). At the target scale a single
  Redis is the right answer; see README for the cluster story.

  Return: flat integer array
      [1] allowed(1/0)   [2] retryAfterMs   [3] N
      then N triples: allowed, remaining, limit

  Requires Redis 7+: before 7.0 scripts were replicated verbatim, so TIME was
  rejected as non-deterministic. From 7.0 effect replication is the default.
]]

local ruleCount = tonumber(ARGV[1])
if ruleCount == nil or ruleCount < 0 then
  return redis.error_reply('limiter: ARGV[1] must be a non-negative rule count')
end
if #ARGV ~= 1 + ruleCount * 3 then
  return redis.error_reply('limiter: expected 1 + 3*N arguments, got ' .. #ARGV)
end

local nowParts = redis.call('TIME')
local now = tonumber(nowParts[1]) * 1000 + math.floor(tonumber(nowParts[2]) / 1000)

local allowedAll = true
local maxRetryMs = 0
local decisions = {}
local currKeys = {}

for i = 1, ruleCount do
  local base = 2 + (i - 1) * 3
  local key = ARGV[base]
  local limit = tonumber(ARGV[base + 1])
  local windowMs = tonumber(ARGV[base + 2])

  if key == nil or key == '' or limit == nil or limit <= 0 or windowMs == nil or windowMs <= 0 then
    return redis.error_reply('limiter: malformed rule at index ' .. i)
  end

  local windowStart = math.floor(now / windowMs) * windowMs
  local currKey = key .. ':' .. string.format('%.0f', windowStart)
  local prevKey = key .. ':' .. string.format('%.0f', windowStart - windowMs)

  local curr = tonumber(redis.call('GET', currKey) or '0')
  local prev = tonumber(redis.call('GET', prevKey) or '0')

  local elapsed = (now - windowStart) / windowMs
  local estimate = prev * (1 - elapsed) + curr

  -- Reserve one slot for the request being evaluated.
  local allowed = (estimate + 1) <= limit
  local retryMs = 0

  if not allowed then
    allowedAll = false

    if curr + 1 > limit then
      -- This window alone is at or over the limit, so waiting inside it cannot
      -- help. Finish the window, then let the count decay (it becomes `prev`)
      -- until a slot opens.
      local toRollover = windowStart + windowMs - now
      local target = limit - 1
      local decay = 0
      if curr > 0 and target < curr then
        decay = windowMs * (1 - (target / curr))
        if decay < 0 then decay = 0 end
      end
      retryMs = toRollover + decay
    else
      -- Only decayed previous-window traffic blocks us. Solve
      -- prev * (1 - e) + curr + 1 <= limit for the earliest e in [0, 1].
      local target = limit - 1 - curr
      local e = 0
      if prev > 0 then
        e = 1 - (target / prev)
      end
      if e < 0 then e = 0 end
      if e > 1 then e = 1 end
      retryMs = windowStart + windowMs * e - now
    end

    if retryMs < 1 then retryMs = 1 end
    if retryMs > maxRetryMs then maxRetryMs = retryMs end
  end

  decisions[i] = {
    allowed = allowed,
    remaining = allowed and math.max(0, limit - math.floor(estimate) - 1) or 0,
    limit = limit,
  }
  currKeys[i] = currKey
end

-- Consume budget only when *every* dimension allows the request. Otherwise a
-- client blocked by its IP limit would still be burning its user quota on
-- requests that were never served, and could never climb back out.
if allowedAll then
  for i = 1, ruleCount do
    local windowMs = tonumber(ARGV[2 + (i - 1) * 3 + 2])
    redis.call('INCR', currKeys[i])
    -- Two full windows: the key is needed as `prev` for the entire window
    -- after it stops being `curr`. The extra second absorbs rounding.
    redis.call('PEXPIRE', currKeys[i], math.floor(windowMs * 2) + 1000)
  end
end

local out = { allowedAll and 1 or 0, math.floor(maxRetryMs), ruleCount }
for i = 1, ruleCount do
  local d = decisions[i]
  out[#out + 1] = d.allowed and 1 or 0
  out[#out + 1] = d.remaining
  out[#out + 1] = d.limit
end
return out
