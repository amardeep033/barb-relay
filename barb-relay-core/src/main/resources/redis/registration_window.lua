-- One shared, expiring registration budget per hashed client IP; rejected calls do not extend the window.
local maximum = tonumber(ARGV[1])
local seconds = tonumber(ARGV[2])
local current = redis.call('GET', KEYS[1])
if not current then
    redis.call('SET', KEYS[1], 1, 'EX', seconds)
    return 0
end
if tonumber(current) >= maximum then
    return math.max(1, redis.call('TTL', KEYS[1]))
end
redis.call('INCR', KEYS[1])
return 0
