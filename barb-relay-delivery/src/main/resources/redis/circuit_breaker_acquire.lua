-- KEYS[1]: endpoint breaker; ARGV: probe owner, probe lease ms, state TTL ms.
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local state = redis.call('HGET', KEYS[1], 'state') or 'CLOSED'
local generation = redis.call('HGET', KEYS[1], 'generation')
if state == 'CLOSED' then
    if not generation then
        generation = ARGV[1]
        redis.call('HSET', KEYS[1], 'state', 'CLOSED', 'failures', 0, 'generation', generation)
    end
    redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[3]))
    return 'C:' .. generation
end
if state == 'OPEN' and now < (tonumber(redis.call('HGET', KEYS[1], 'open_until')) or 0) then
    return ''
end
if state == 'HALF_OPEN' and now < (tonumber(redis.call('HGET', KEYS[1], 'probe_until')) or 0) then
    return ''
end
if state ~= 'OPEN' and state ~= 'HALF_OPEN' then
    return redis.error_reply('Invalid circuit breaker state')
end
generation = ARGV[1]
redis.call('HSET', KEYS[1], 'state', 'HALF_OPEN', 'generation', generation,
    'probe_owner', ARGV[1], 'probe_until', now + tonumber(ARGV[2]))
redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[3]))
return 'H:' .. generation .. ':' .. ARGV[1]
