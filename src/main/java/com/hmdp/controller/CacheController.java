package com.hmdp.controller;

import javax.annotation.Resource;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.hmdp.cache.CacheMetrics;
import com.hmdp.cache.CacheService;
import com.hmdp.dto.Result;

@RestController
@RequestMapping("/cache")
public class CacheController {
    
    @Resource
    private CacheService cacheService;

    @GetMapping("/metrics")
    public Result getMetrics() {
        CacheMetrics.CacheMetricsSnapshot snapshot = cacheService.getMetrics();
        java.util.Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("l1Hit", snapshot.l1Hit);
        result.put("l1NullHit", snapshot.l1NullHit);
        result.put("l1Miss", snapshot.l1Miss);
        result.put("l2Hit", snapshot.l2Hit);
        result.put("l2NullHit", snapshot.l2NullHit);
        result.put("l2Miss", snapshot.l2Miss);
        result.put("bloomFilterReject", snapshot.bloomFilterReject);
        result.put("breakdownAcquired", snapshot.breakdownAcquired);
        result.put("breakdownFailed", snapshot.breakdownFailed);
        result.put("logicalRebuildSuccess", snapshot.logicalRebuildSuccess);
        result.put("logicalRebuildFailure", snapshot.logicalRebuildFailure);
        result.put("evictions", snapshot.evictions);
        return Result.ok(result);
    }
}



