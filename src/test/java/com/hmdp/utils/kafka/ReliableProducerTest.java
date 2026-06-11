package com.hmdp.utils.kafka;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.util.concurrent.ListenableFuture;
import org.springframework.util.concurrent.SettableListenableFuture;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReliableProducerTest {

    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;

    @Test
    void shouldDelegateAsyncSendToKafkaTemplate() {
        SettableListenableFuture<SendResult<String, String>> future = new SettableListenableFuture<>();
        when(kafkaTemplate.send("test.topic", "biz-1", "{\"k\":\"v\"}")).thenReturn(future);

        ReliableProducer producer = new ReliableProducer(kafkaTemplate);
        ListenableFuture<SendResult<String, String>> result = producer.sendAsync("test.topic", "biz-1", "{\"k\":\"v\"}");

        assertSame(future, result);
        verify(kafkaTemplate).send("test.topic", "biz-1", "{\"k\":\"v\"}");
    }
}
