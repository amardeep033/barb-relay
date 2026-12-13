-- ARGV: permit, outcome (success/failure), threshold, open ms, state TTL ms, new generation.
local state = redis.call('HGET', KEYS[1], 'state') or 'CLOSED'
local generation = redis.call('HGET', KEYS[1], 'generation')
local mode, permitGeneration, owner = string.match(ARGV[1], '^([CH]):([%w%-]+):?(.*)$')
if not mode or permitGeneration ~= generation then return 0 end
if mode == 'C' and state ~= 'CLOSED' then return 0 end
if mode == 'H' and (state ~= 'HALF_OPEN' or redis.call('HGET', KEYS[1], 'probe_owner') ~= owner) then return 0 end
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
if ARGV[2] == 'success' then
    if mode == 'H' then generation = ARGV[6] end
    redis.call('HSET', KEYS[1], 'state', 'CLOSED', 'failures', 0, 'generation', generation)
    redis.call('HDEL', KEYS[1], 'probe_owner', 'probe_until', 'open_until')
elseif ARGV[2] == 'failure' then
    local failures = tonumber(redis.call('HGET', KEYS[1], 'failures') or '0') + 1
    if mode == 'H' or failures >= tonumber(ARGV[3]) then
        redis.call('HSET', KEYS[1], 'state', 'OPEN', 'failures', failures,
            'generation', ARGV[6], 'open_until', now + tonumber(ARGV[4]))
        redis.call('HDEL', KEYS[1], 'probe_owner', 'probe_until')
    else
        redis.call('HSET', KEYS[1], 'state', 'CLOSED', 'failures', failures, 'generation', generation)
    end
else
    return redis.error_reply('Invalid circuit breaker outcome')
end
redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[5]))
return 1
