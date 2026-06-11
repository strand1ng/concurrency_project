package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.io.Serializable;
import java.time.LocalDateTime;

@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_kafka_outbox")
public class KafkaOutboxMessage implements Serializable {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private String businessId;

    private String topic;

    private String messageKey;

    private String eventType;

    private String payload;

    private Integer status;

    private Integer retryCount;

    private Integer maxRetryCount;

    private LocalDateTime nextRetryTime;

    private String lastError;

    @Version
    private Integer version;

    private LocalDateTime createdTime;

    private LocalDateTime updatedTime;
}
