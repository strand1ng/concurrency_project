package com.hmdp.service;

public interface SeckillVoucherRedisSyncService {

    void syncStockToRedis(Long voucherId, Integer stock, String source);
}
