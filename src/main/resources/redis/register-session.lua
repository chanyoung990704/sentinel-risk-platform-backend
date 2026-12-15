-- 세션 목록은 가장 오래 유효한 기기보다 먼저 사라지면 안 된다.
local old = redis.call('PTTL', KEYS[1])
local ttl = tonumber(ARGV[2])
if old == -1 then
    -- 기존 영구 목록은 다른 기기의 잔여 시간이 불명확하므로 한 유효기간을 보장한다.
    ttl = math.max(ttl, tonumber(ARGV[3]))
end
redis.call('SADD', KEYS[1], ARGV[1])
if old < ttl then redis.call('PEXPIRE', KEYS[1], ttl) end
return redis.call('PTTL', KEYS[1])
