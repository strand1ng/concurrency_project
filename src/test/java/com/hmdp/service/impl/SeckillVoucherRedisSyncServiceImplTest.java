package com.hmdp.service.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SeckillVoucherRedisSyncServiceImplTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private SeckillVoucherRedisSyncServiceImpl service;

    @Test
    void shouldSyncVoucherStockToRedis() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        service.syncStockToRedis(18L, 50, "test");

        verify(valueOperations).set("seckill:stock:18", "50");
    }
}
