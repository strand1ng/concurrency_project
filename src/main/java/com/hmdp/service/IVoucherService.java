package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.dto.Result;
import com.hmdp.entity.Voucher;

public interface IVoucherService extends IService<Voucher> {

    Result queryVoucherOfShop(Long shopId);
    
    Result queryVoucherOfShopWithCache(Long shopId);

    void addSeckillVoucher(Voucher voucher);

    /**
     * 订阅优惠券 (高并发优先级队列)
     */
    Result subscribeVoucher(Long voucherId);

    /**
     * 触发优惠券库存回流通知 (批量去重、控频推送)
     */
    Result triggerVoucherNotification(Long voucherId, Integer limit);

    /**
     * 发布库存回流事件，驱动通知链路
     */
    Result publishVoucherStockRefillEvent(Long voucherId, Integer refilledStock, Long delaySeconds);

    /**
     * 秒杀券的抢购资格预热
     * @param voucherId
     * @return
     */
    // Result reserveVoucher(Long voucherId);

    /**
     * 秒杀券的抢购资格预热
     * @param voucherId
     * @param limit
     * @return
     */
    Result preheatVoucherReservations(Long voucherId, Integer limit);

    Result queryNotifyStatus(String businessId);
}
