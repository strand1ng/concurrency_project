package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.entity.KafkaOutboxMessage;
import com.hmdp.mapper.KafkaOutboxMessageMapper;
import com.hmdp.service.IKafkaOutboxService;
import com.hmdp.utils.kafka.KafkaOutboxStatus;
import com.hmdp.utils.kafka.ReliableKafkaMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

@Service
@Slf4j
public class KafkaOutboxServiceImpl extends ServiceImpl<KafkaOutboxMessageMapper, KafkaOutboxMessage>
        implements IKafkaOutboxService {

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void savePending(String topic, String messageKey, ReliableKafkaMessage message) {
        KafkaOutboxMessage outboxMessage = new KafkaOutboxMessage()
                .setBusinessId(message.getBusinessId())
                .setTopic(topic)
                .setMessageKey(messageKey)
                .setEventType(message.getEventType())
                .setPayload(cn.hutool.json.JSONUtil.toJsonStr(message))
                .setStatus(KafkaOutboxStatus.PENDING)
                .setRetryCount(0)
                .setMaxRetryCount(message.getMaxRetryCount())
                .setNextRetryTime(LocalDateTime.now())
                .setLastError(null);
        save(outboxMessage);
        log.info("Outbox status transition: CREATED -> PENDING, id={}, businessId={}, topic={}, eventType={}, retryCount={}",
                outboxMessage.getId(), outboxMessage.getBusinessId(), topic, outboxMessage.getEventType(), outboxMessage.getRetryCount());
    }

    @Override
    public List<KafkaOutboxMessage> loadDispatchableMessages(int limit) {
        List<KafkaOutboxMessage> messages = lambdaQuery()
                .in(KafkaOutboxMessage::getStatus, KafkaOutboxStatus.PENDING)
                .le(KafkaOutboxMessage::getNextRetryTime, LocalDateTime.now())
                .orderByAsc(KafkaOutboxMessage::getId)
                .last("limit " + limit)
                .list();
        if (messages != null && !messages.isEmpty()) {
            log.info("Outbox dispatcher fetched {} pending messages", messages.size());
        }
        return messages == null ? Collections.emptyList() : messages;
    }

    @Override
    public boolean markDispatching(Long id) {
        KafkaOutboxMessage current = getById(id);
        if (current == null || current.getStatus() == null || current.getStatus() != KafkaOutboxStatus.PENDING) {
            return false;
        }
        KafkaOutboxMessage updating = new KafkaOutboxMessage()
                .setId(id)
                .setStatus(KafkaOutboxStatus.SENDING)
                .setUpdatedTime(LocalDateTime.now());
        boolean updated = updateById(updating);
        if (updated) {
            KafkaOutboxMessage message = getById(id);
            log.info("Outbox status transition: PENDING -> SENDING, id={}, businessId={}, topic={}",
                    id, message == null ? null : message.getBusinessId(), message == null ? null : message.getTopic());
        }
        return updated;
    }

    @Override
    public void markSent(Long id) {
        KafkaOutboxMessage current = getById(id);
        if (current == null) {
            return;
        }
        KafkaOutboxMessage updating = new KafkaOutboxMessage()
                .setId(id)
                .setStatus(KafkaOutboxStatus.SENT)
                .setLastError(null)
                .setUpdatedTime(LocalDateTime.now());
        updateById(updating);
        KafkaOutboxMessage message = getById(id);
        log.info("Outbox status transition: SENDING -> SENT, id={}, businessId={}, topic={}, retryCount={}",
                id, message == null ? null : message.getBusinessId(), message == null ? null : message.getTopic(),
                message == null ? null : message.getRetryCount());
    }

    @Override
    public void markFailed(Long id, int nextRetryCount, String lastError) {
        KafkaOutboxMessage current = getById(id);
        if (current == null) {
            return;
        }
        KafkaOutboxMessage updating = new KafkaOutboxMessage()
                .setId(id)
                .setStatus(KafkaOutboxStatus.FAILED)
                .setRetryCount(nextRetryCount)
                .setLastError(trim(lastError))
                .setUpdatedTime(LocalDateTime.now())
                .setNextRetryTime(LocalDateTime.now());
        updateById(updating);
        KafkaOutboxMessage message = getById(id);
        log.warn("Outbox status transition: SENDING -> FAILED, id={}, businessId={}, topic={}, retryCount={}, error={}",
                id, message == null ? null : message.getBusinessId(), message == null ? null : message.getTopic(),
                nextRetryCount, trim(lastError));
    }

    @Override
    public int reviveFailedMessages(int limit) {
        List<KafkaOutboxMessage> failedMessages = list(new LambdaQueryWrapper<KafkaOutboxMessage>()
                .eq(KafkaOutboxMessage::getStatus, KafkaOutboxStatus.FAILED)
                .apply("retry_count < max_retry_count")
                .le(KafkaOutboxMessage::getNextRetryTime, LocalDateTime.now())
                .orderByAsc(KafkaOutboxMessage::getId)
                .last("limit " + limit));
        int revived = 0;
        for (KafkaOutboxMessage failedMessage : failedMessages) {
            KafkaOutboxMessage updating = new KafkaOutboxMessage()
                    .setId(failedMessage.getId())
                    .setStatus(KafkaOutboxStatus.PENDING)
                    .setUpdatedTime(LocalDateTime.now());
            boolean success = updateById(updating);
            if (success) {
                revived++;
                log.info("Outbox status transition: FAILED -> PENDING, id={}, businessId={}, retryCount={}",
                        failedMessage.getId(), failedMessage.getBusinessId(), failedMessage.getRetryCount());
            }
        }
        return revived;
    }

    @Override
    public KafkaOutboxMessage getLatestByBusinessId(String businessId) {
        return lambdaQuery()
                .eq(KafkaOutboxMessage::getBusinessId, businessId)
                .orderByDesc(KafkaOutboxMessage::getId)
                .last("limit 1")
                .one();
    }

    @Override
    public List<KafkaOutboxMessage> listLatest(int limit) {
        return lambdaQuery()
                .orderByDesc(KafkaOutboxMessage::getId)
                .last("limit " + limit)
                .list();
    }

    private String trim(String value) {
        if (value == null) {
            return null;
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }
}
