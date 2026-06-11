package com.hmdp.service.impl;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.interfaces.KafkaIdempotent;
import com.hmdp.utils.kafka.KafkaConsumerCommitHelper;
import com.hmdp.utils.kafka.KafkaMessageExceptions;
import com.hmdp.utils.kafka.KafkaRetryRouter;
import com.hmdp.utils.kafka.KafkaTopics;
import com.hmdp.utils.kafka.ReliableKafkaMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class VoucherNotifyConsumer {

    private final StringRedisTemplate stringRedisTemplate;
    private final KafkaRetryRouter kafkaRetryRouter;

    @KafkaIdempotent(key = "#json.getStr('businessId')", ttl = 86400)
    @KafkaListener(topics = KafkaTopics.VOUCHER_NOTIFY, groupId = "voucher-notify-send-group",
            containerFactory = "kafkaListenerContainerFactory")
    public void onVoucherNotify(ConsumerRecord<String, String> record, Consumer<String, String> consumer) {
        ReliableKafkaMessage message = JSONUtil.toBean(record.value(), ReliableKafkaMessage.class);
        JSONObject payload = JSONUtil.parseObj(message.getPayload());
        try {
            Long voucherId = payload.getLong("voucherId");
            String userId = payload.getStr("userId");
            if (voucherId == null || userId == null) {
                throw new KafkaMessageExceptions.BizException("通知消息缺少核心业务字段");
            }

            String sentKey = "voucher:notify:sent:" + voucherId;
            String detailKey = "voucher:notify:detail:" + voucherId + ":" + userId;
            stringRedisTemplate.opsForSet().add(sentKey, userId);
            stringRedisTemplate.opsForValue().set(detailKey, record.value());

            log.info("优惠券通知发送完成, voucherId={}, userId={}, msgId={}", voucherId, userId, message.getMsgId());
            KafkaConsumerCommitHelper.commit(consumer, record);
        } catch (KafkaMessageExceptions.BizException e) {
            kafkaRetryRouter.routeAudit(message, payload, e.getMessage());
            KafkaConsumerCommitHelper.commit(consumer, record);
            throw e;
        } catch (Exception e) {
            kafkaRetryRouter.routeRetry(message, payload);
            throw new KafkaMessageExceptions.RetryableException("Voucher notify failed", e);
        }
    }
}
