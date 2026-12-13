-- Return an unused half-open probe immediately to OPEN; closed permits need no cleanup.
local mode, generation, owner = string.match(ARGV[1], '^([CH]):([%w%-]+):?(.*)$')
if mode ~= 'H' or redis.call('HGET', KEYS[1], 'state') ~= 'HALF_OPEN'
        or redis.call('HGET', KEYS[1], 'generation') ~= generation
        or redis.call('HGET', KEYS[1], 'probe_owner') ~= owner then return 0 end
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
redis.call('HSET', KEYS[1], 'state', 'OPEN', 'open_until', now)
redis.call('HDEL', KEYS[1], 'probe_owner', 'probe_until')
redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[2]))
return 1
