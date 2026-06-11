-- KEYS[1]: 黑名单库前缀 (如 blacklist:ip:)
-- KEYS[2]: 用户的滑动窗口KEY (如 ddos:ip:192.168.1.1)
-- ARGV[1]: 用户 IP 或 ID
-- ARGV[2]: 窗口大小 (毫秒，例如 5000)
-- ARGV[3]: DDOS恶意请求阈值 (例如 5秒内 10次)
-- ARGV[4]: 当前时间戳 (毫秒)
-- ARGV[5]: 黑名单封禁时长 (毫秒，例如 3600000 即 1小时)


local blacklist_key = KEYS[1] .. ARGV[1]
local window_key = KEYS[2]
local window_size = tonumber(ARGV[2])
local ban_threshold = tonumber(ARGV[3])
local now = tonumber(ARGV[4])
local ban_duration = tonumber(ARGV[5])

-- 1. 黑名单校验（最强制拦截）
if redis.call('EXISTS', blacklist_key) == 1 then
    return -1 -- 命中黑名单，直接死刑
end

-- 2. 滑动窗口安全防护
-- 移除窗口外的所有陈旧数据
redis.call('ZREMRANGEBYSCORE', window_key, 0, now - window_size)
-- 获取当前窗口内真实的总访问次数
local req_count = redis.call('ZCARD', window_key)

-- 3. 判断是否达到 DDOS 攻击阈值
if req_count >= ban_threshold then
    -- 罪大恶极：动态拉黑
    redis.call('SET', blacklist_key, '1', 'PX', ban_duration)
    -- 可以选择把窗口数据清掉，也可以留着（其实已经被拉黑了，不影响）
    redis.call('DEL', window_key)
    return -2 -- 执行由于暴刷导致的动态拉黑
else
    -- 记录本次请求
    redis.call('ZADD', window_key, now, now .. '-' .. math.random(10000, 99999))
    redis.call('PEXPIRE', window_key, window_size) -- 延长窗口过期保障不泄露
    return 1 -- 滑动窗口安检通过
end
