package com.hmdp.utils.kafka;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class ReliableKafkaMessage {

    private String msgId;
    private String businessId;
    private String messageKey;
    private String eventType;
    private String originalTopic;
    private Integer retryCount;
    private Integer maxRetryCount;
    private Long nextDeliverAt;
    private Object payload;
    private Long createdAt;
}
