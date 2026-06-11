package com.hmdp.service.impl;

import com.hmdp.service.SeckillVoucherRedisSyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import static com.hmdp.utils.RedisConstants.SECKILL_STOCK_KEY;

@Service
@RequiredArgsConstructor
@Slf4j
public class SeckillVoucherRedisSyncServiceImpl implements SeckillVoucherRedisSyncService {

    private final StringRedisTemplate stringRedisTemplate;

    @Override
    public void syncStockToRedis(Long voucherId, Integer stock, String source) {
        if (voucherId == null || stock == null) {
            throw new IllegalArgumentException("voucherId and stock must not be null");
        }
        String redisKey = SECKILL_STOCK_KEY + voucherId;
        stringRedisTemplate.opsForValue().set(redisKey, String.valueOf(stock));
        log.info("Seckill voucher stock synced to redis, source={}, voucherId={}, stock={}, redisKey={}",
                source, voucherId, stock, redisKey);
    }
}
