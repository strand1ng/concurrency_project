package com.hmdp.controller;


import com.hmdp.dto.Result;
import com.hmdp.service.IVoucherOrderKafkaService;
import com.hmdp.service.IVoucherOrderService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

@RestController
@RequestMapping("/voucher-order")
public class VoucherOrderController {
    @Resource
    private IVoucherOrderService  voucherOrderService;
    
    @Resource
    private com.hmdp.service.IVoucherOrderKafkaService voucherOrderKafkaService;

    @PostMapping("seckill/{id}")
    public Result seckillVoucher(@PathVariable("id") Long voucherId) {
        return voucherOrderService.seckillVoucher(voucherId);
    }

    @PostMapping("seckill-kafka/{id}")
    public Result seckillVoucherKafka(@PathVariable("id") Long voucherId) {
        return voucherOrderKafkaService.seckillVoucher(voucherId);
    }

    @PostMapping("cancel/{id}")
    public Result cancelOrder(@PathVariable("id") Long orderId) {
        return voucherOrderService.cancelOrderForTest(orderId);
    }

    @PostMapping("pay-success/{id}")
    public Result paySuccess(@PathVariable("id") Long orderId) {
        return voucherOrderService.handlePaymentSuccessForTest(orderId);
    }
}
