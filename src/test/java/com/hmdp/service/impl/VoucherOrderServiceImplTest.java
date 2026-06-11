package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.utils.kafka.KafkaTopics;
import com.hmdp.utils.kafka.OutboxEventPublisher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class VoucherOrderServiceImplTest {

    @Spy
    @InjectMocks
    private VoucherOrderServiceImpl voucherOrderService;

    @Mock
    private OutboxEventPublisher outboxEventPublisher;

    @Test
    void shouldPublishAutoRefundEventWhenCanceledOrderGetsPaid() {
        VoucherOrder order = new VoucherOrder();
        order.setId(1001L);
        order.setUserId(1L);
        order.setVoucherId(18L);
        order.setStatus(4);
        doReturn(order).when(voucherOrderService).getById(1001L);

        Result result = voucherOrderService.handlePaymentSuccessForTest(1001L);

        verify(outboxEventPublisher).publish(
                eq(KafkaTopics.ORDER_AUTO_REFUND),
                eq("voucher-order-refund:1001"),
                eq("voucher-order-refund:1001"),
                eq("ORDER_AUTO_REFUND"),
                any());
        assertEquals("已触发自动退款流程", result.getData());
    }

    @Test
    void shouldCancelCreatedOrderForTestScenario() {
        VoucherOrder order = new VoucherOrder();
        order.setId(1002L);
        order.setUserId(2L);
        order.setVoucherId(19L);
        order.setStatus(1);
        doReturn(order).when(voucherOrderService).getById(1002L);
        doReturn(true).when(voucherOrderService).updateById(order);

        Result result = voucherOrderService.cancelOrderForTest(1002L);

        verify(voucherOrderService).updateById(order);
        assertEquals(4, order.getStatus());
        assertTrue(String.valueOf(result.getData()).contains("取消"));
    }
}
