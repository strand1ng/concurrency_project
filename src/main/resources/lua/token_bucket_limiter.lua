-- KEYS[1] 令牌桶总量存放 Key (e.g. rate:token:ip)
-- KEYS[2] 上次刷新时间戳 Key (e.g. rate:timestamp:ip)
-- ARGV[1] 桶容量 / 突发承受能力 (Capacity，如 5个)
-- ARGV[2] 令牌生成速率 (每秒生成的令牌数，如 2个/秒)
-- ARGV[3] 请求所需令牌数量 (通常为 1)
-- ARGV[4] 当前时间戳 (毫秒)

local bucket_key = KEYS[1]
local timestamp_key = KEYS[2]
local capacity = tonumber(ARGV[1])
local rate = tonumber(ARGV[2])
local requested = tonumber(ARGV[3])
local now = tonumber(ARGV[4])

-- 获取当前桶内令牌数和上次更新时间
local current_tokens = tonumber(redis.call("GET", bucket_key))
local last_refreshed = tonumber(redis.call("GET", timestamp_key))

-- 初始化：如果是第一次访问，假定桶是满的
if current_tokens == nil then
    current_tokens = capacity
    last_refreshed = now
end

-- 就算令牌生成
local time_passed_ms = math.max(0, now - last_refreshed)
-- 增量令牌 = 流逝的秒数 * 生成速率 （注意：向下取整避免预支未来令牌）
local generated_tokens = math.floor((time_passed_ms / 1000) * rate)

-- 不可超越桶容量上限
local new_tokens = math.min(capacity, current_tokens + generated_tokens)

if new_tokens >= requested then
    -- 【授权通过】：扣减令牌并更新时间与量
    new_tokens = new_tokens - requested
    redis.call("SET", bucket_key, new_tokens)
    -- 更新刷新时间戳
    redis.call("SET", timestamp_key, now)
    
    -- 附加操作：设置过期时间防止冷数据积压（给60秒无访问自毁）
    redis.call("PEXPIRE", bucket_key, 60000)
    redis.call("PEXPIRE", timestamp_key, 60000)
    
    return 1 -- 请求成功 (授权)
else
    -- 【被限流】：不扣减任何数据，不更新时间戳，直接拒绝前置请求
    return 0 -- 服务降级/拒绝
end
