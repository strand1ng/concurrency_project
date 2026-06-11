package com.hmdp.interfaces.aspects;

import com.hmdp.interfaces.KafkaIdempotent;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.kafka.support.Acknowledgment;

import java.lang.annotation.Annotation;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KafkaIdempotentAspectTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private ProceedingJoinPoint joinPoint;
    @Mock
    private MethodSignature methodSignature;
    @Mock
    private Acknowledgment acknowledgment;

    @Test
    void shouldAcknowledgeDuplicateMessageAndSkipBusinessLogic() throws Throwable {
        KafkaIdempotentAspect aspect = new KafkaIdempotentAspect(stringRedisTemplate);
        ConsumerRecord<String, String> record = new ConsumerRecord<>("topic", 0, 0L, "key",
                "{\"businessKey\":\"duplicate-key\",\"payload\":{}}");

        when(joinPoint.getArgs()).thenReturn(new Object[]{record, acknowledgment});
        when(joinPoint.getSignature()).thenReturn(methodSignature);
        when(methodSignature.getParameterNames()).thenReturn(new String[]{"record", "acknowledgment"});
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any()))
                .thenReturn(Boolean.FALSE);

        Object result = aspect.around(joinPoint, annotation());

        assertNull(result);
        verify(acknowledgment).acknowledge();
        verify(joinPoint, never()).proceed();
    }

    @Test
    void shouldDeleteIdempotentKeyWhenBusinessFails() throws Throwable {
        KafkaIdempotentAspect aspect = new KafkaIdempotentAspect(stringRedisTemplate);
        ConsumerRecord<String, String> record = new ConsumerRecord<>("topic", 0, 0L, "key",
                "{\"businessKey\":\"biz-2\",\"payload\":{}}");

        when(joinPoint.getArgs()).thenReturn(new Object[]{record, acknowledgment});
        when(joinPoint.getSignature()).thenReturn(methodSignature);
        when(methodSignature.getParameterNames()).thenReturn(new String[]{"record", "acknowledgment"});
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), anyLong(), any()))
                .thenReturn(Boolean.TRUE);
        when(joinPoint.proceed()).thenThrow(new IllegalStateException("boom"));

        assertThrows(IllegalStateException.class, () -> aspect.around(joinPoint, annotation()));
        verify(stringRedisTemplate).delete("kafka:idempotent:biz-2");
    }

    private KafkaIdempotent annotation() {
        return new KafkaIdempotent() {
            @Override
            public String key() {
                return "#json.getStr('businessKey')";
            }

            @Override
            public long ttl() {
                return 60L;
            }

            @Override
            public Class<? extends Annotation> annotationType() {
                return KafkaIdempotent.class;
            }
        };
    }
}
