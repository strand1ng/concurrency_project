package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.entity.KafkaOutboxMessage;
import com.hmdp.utils.kafka.ReliableKafkaMessage;

import java.util.List;

public interface IKafkaOutboxService extends IService<KafkaOutboxMessage> {

    void savePending(String topic, String messageKey, ReliableKafkaMessage message);

    List<KafkaOutboxMessage> loadDispatchableMessages(int limit);

    boolean markDispatching(Long id);

    void markSent(Long id);

    void markFailed(Long id, int nextRetryCount, String lastError);

    int reviveFailedMessages(int limit);

    KafkaOutboxMessage getLatestByBusinessId(String businessId);

    List<KafkaOutboxMessage> listLatest(int limit);
}
