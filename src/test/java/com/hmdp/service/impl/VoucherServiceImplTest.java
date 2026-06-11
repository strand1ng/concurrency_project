package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.utils.kafka.KafkaTopics;
import com.hmdp.utils.kafka.OutboxEventPublisher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VoucherServiceImplTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private ZSetOperations<String, String> zSetOperations;
    @Mock
    private OutboxEventPublisher outboxEventPublisher;

    @Test
    void shouldDispatchVoucherNotificationsThroughOutbox() {
        VoucherServiceImpl service = new VoucherServiceImpl();
        ReflectionTestUtils.setField(service, "stringRedisTemplate", stringRedisTemplate);
        ReflectionTestUtils.setField(service, "outboxEventPublisher", outboxEventPublisher);

        Set<ZSetOperations.TypedTuple<String>> tuples =
                Collections.singleton(new DefaultTypedTuple<>("1001", 99D));

        when(stringRedisTemplate.opsForZSet()).thenReturn(zSetOperations);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(zSetOperations.popMax("coupon_sub:1", 10)).thenReturn(tuples);
        when(valueOperations.setIfAbsent(eq("notify:1:1001"), eq("1"), eq(7L), eq(TimeUnit.DAYS)))
                .thenReturn(Boolean.TRUE);
        when(valueOperations.increment(org.mockito.ArgumentMatchers.startsWith("user_notify_count:1001:")))
                .thenReturn(1L);

        Result result = service.triggerVoucherNotification(1L, 10);

        verify(outboxEventPublisher).publish(
                eq(KafkaTopics.VOUCHER_NOTIFY),
                eq("voucher-notify:1:1001"),
                eq("voucher-notify:1:1001"),
                eq("VOUCHER_NOTIFY"),
                anyMap());
        assertTrue(String.valueOf(result.getData()).contains("1"));
    }

    @Test
    void shouldSendDelayedRefillEventWhenDelaySpecified() {
        VoucherServiceImpl service = new VoucherServiceImpl();
        ReflectionTestUtils.setField(service, "outboxEventPublisher", outboxEventPublisher);

        Result result = service.publishVoucherStockRefillEvent(2L, 5, 30L);

        verify(outboxEventPublisher).publishRaw(
                eq(KafkaTopics.RETRY_30S),
                org.mockito.ArgumentMatchers.startsWith("voucher-refill:2:"),
                org.mockito.ArgumentMatchers.any());
        assertTrue(String.valueOf(result.getData()).contains("延迟"));
    }
}
