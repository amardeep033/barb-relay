-- Only remove the caller's unique permit; another worker owns every other member.
return redis.call('ZREM', KEYS[1], ARGV[1])
