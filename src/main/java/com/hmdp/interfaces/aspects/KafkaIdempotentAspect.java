package com.hmdp.interfaces.aspects;

import java.util.concurrent.TimeUnit;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.interfaces.KafkaIdempotent;
import com.hmdp.utils.kafka.KafkaMessageExceptions;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Aspect
@Component
@RequiredArgsConstructor
@Slf4j
public class KafkaIdempotentAspect {

    private static final String IDEMPOTENT_KEY_PREFIX = "kafka:idempotent:";

    private final StringRedisTemplate redisTemplate;
    private final ExpressionParser parser = new SpelExpressionParser();

    @Around("@annotation(idempotent)")
    public Object around(ProceedingJoinPoint joinPoint, KafkaIdempotent idempotent) throws Throwable {
        try {
            String key = parseKey(joinPoint, idempotent.key());
            if (StrUtil.isBlank(key)) {
                throw new IllegalArgumentException("Kafka idempotent key resolved to blank");
            }
            String redisKey = IDEMPOTENT_KEY_PREFIX + key;

            Boolean success = redisTemplate.opsForValue().setIfAbsent(redisKey, "1", idempotent.ttl(), TimeUnit.SECONDS);
            if (Boolean.FALSE.equals(success)) {
                acknowledgeIfPresent(joinPoint.getArgs());
                log.info("Duplicate kafka message skipped, key={}", key);
                return null;
            }

            return joinPoint.proceed();
        } catch (KafkaMessageExceptions.BizException e) {
            // BizException = non-retryable → keep idempotent key to prevent reprocessing
            log.warn("Kafka idempotent: BizException, preserving key");
            throw e;
        } catch (Throwable e) {
            // Retryable exception → delete idempotent key so Kafka can retry
            String payload = extractPayload(joinPoint.getArgs());
            String bestKey = null;
            try {
                bestKey = parseKey(joinPoint, idempotent.key());
            } catch (Exception ignored) {
            }
            if (StrUtil.isNotBlank(bestKey)) {
                redisTemplate.delete(IDEMPOTENT_KEY_PREFIX + bestKey);
            }
            log.error("Kafka idempotent aspect failed (retryable), key={}, payload={}", bestKey, payload, e);
            throw e;
        }
    }

    private String parseKey(ProceedingJoinPoint joinPoint, String spEL) {
        StandardEvaluationContext context = new StandardEvaluationContext();
        Object[] args = joinPoint.getArgs();
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        String[] parameterNames = signature.getParameterNames();

        ConsumerRecord<?, ?> record = null;
        String payload = null;
        JSONObject json = null;

        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            context.setVariable("arg" + i, arg);
            context.setVariable("p" + i, arg);
            if (parameterNames != null && i < parameterNames.length) {
                context.setVariable(parameterNames[i], arg);
            }
            if (arg instanceof ConsumerRecord) {
                record = (ConsumerRecord<?, ?>) arg;
                Object value = record.value();
                payload = value == null ? null : String.valueOf(value);
            } else if (arg instanceof String && payload == null) {
                payload = (String) arg;
            }
        }

        if (StrUtil.isNotBlank(payload) && JSONUtil.isTypeJSON(payload)) {
            json = JSONUtil.parseObj(payload);
        }

        context.setVariable("record", record);
        context.setVariable("payload", payload);
        context.setVariable("json", json);

        String key = parser.parseExpression(spEL).getValue(context, String.class);
        if (StrUtil.isBlank(key) && json != null) {
            key = StrUtil.blankToDefault(json.getStr("businessKey"), json.getStr("msgId"));
        }
        return key;
    }

    private String extractPayload(Object[] args) {
        for (Object arg : args) {
            if (arg instanceof ConsumerRecord) {
                Object value = ((ConsumerRecord<?, ?>) arg).value();
                return value == null ? null : String.valueOf(value);
            }
            if (arg instanceof String) {
                return (String) arg;
            }
        }
        return null;
    }

    private void acknowledgeIfPresent(Object[] args) {
        for (Object arg : args) {
            if (arg instanceof Acknowledgment) {
                ((Acknowledgment) arg).acknowledge();
                return;
            }
        }
    }
}
