-- Atomically refill and consume one token using the Redis server clock.
-- KEYS[1]: application bucket; ARGV: tokens/second, burst seconds, key TTL milliseconds.
local rate = tonumber(ARGV[1])
local burst_seconds = tonumber(ARGV[2])
local ttl_ms = tonumber(ARGV[3])
local capacity = rate * burst_seconds
local now = redis.call('TIME')
local now_ms = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
local bucket = redis.call('HMGET', KEYS[1], 'tokens', 'last_refill_ms')
local tokens = tonumber(bucket[1]) or capacity
local last = tonumber(bucket[2]) or now_ms
local elapsed = math.max(0, now_ms - last)
tokens = math.min(capacity, tokens + elapsed * rate / 1000)
local allowed = 0
if tokens >= 1 then
    tokens = tokens - 1
    allowed = 1
end
redis.call('HSET', KEYS[1], 'tokens', tokens, 'last_refill_ms', math.max(now_ms, last))
redis.call('PEXPIRE', KEYS[1], math.max(ttl_ms, burst_seconds * 1000))
return allowed
