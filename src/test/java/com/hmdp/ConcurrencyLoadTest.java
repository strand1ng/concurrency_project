package com.hmdp;

import com.hmdp.service.IShopService;
import com.hmdp.utils.cache.DoubleCacheUtils;

import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import javax.annotation.Resource;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_KEY;
import static org.mockito.ArgumentMatchers.doubleThat;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 模拟高并发压测（缓存击穿、穿透防护测试）
 */
@Slf4j
@SpringBootTest
@DirtiesContext
class ConcurrencyLoadTest {

    @Resource
    private IShopService shopService;

    // 模拟的并发线程数（模拟并发访问同一个商品ID）
    private static final int CONCURRENCY_LEVEL = 2000;

    @Resource
    private DoubleCacheUtils doubleCacheUtils;


    @Test
    void testDoubleCacheConcurrency() throws InterruptedException {
        // 创建线程池
        ExecutorService executorService = Executors.newFixedThreadPool(CONCURRENCY_LEVEL);
        
        // CountDownLatch 确保所有线程在同一瞬间起跑（真正模拟极端的瞬间高并发）
        CountDownLatch readyLatch = new CountDownLatch(CONCURRENCY_LEVEL);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch finishLatch = new CountDownLatch(CONCURRENCY_LEVEL);

        log.info("========== 压测准备就绪，准备发起大军冲锋 ==========");
        
        AtomicInteger successCount = new AtomicInteger(0);

        // TODO 在这里预热下，将要测试的数据提前放入本地内存+redis
        shopService.queryById(11L);
        doubleCacheUtils.evictLocalCache(CACHE_SHOP_KEY + 11L);

        for (int i = 0; i < CONCURRENCY_LEVEL; i++) {
            executorService.submit(() -> {
                try {
                    // 该线程准备好了
                    readyLatch.countDown();                    
                
                    // 在阀门处等待指令，一声令下所有人同时查询！
                    startLatch.await();
                    
                    // 核心压测：同时查询 ID 值为 1 的店铺（这是热点数据）
                    // 只有拿到分布式锁的那个线程会真正去查库，其余的会被你的拦截并在之后从双级缓存获取
                    shopService.queryById(11L);
                    
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    log.error("压测线程发生异常", e);
                } finally {
                    finishLatch.countDown();
                }
            });
        }

        // 等待所有 1000 个线程真正准备完成
        readyLatch.await();
        log.info("========== 1000个线程组装完毕，3、2、1 发射！ ==========");
        long startTime = System.currentTimeMillis();
        
        // 【打响发令枪】，瞬间释放 1000 个高并发请求
        startLatch.countDown();
        
        // 等待所有线程执行完
        finishLatch.await();
        long endTime = System.currentTimeMillis();

        log.info("========== 🚀 压测完成 🚀 ==========");
        log.info("总耗时: {} 毫秒", (endTime - startTime));
        log.info("成功处理请求数: {}", successCount.get());
        log.info("可以去控制台搜一下 'SELECT' 或者 Mybatis 的日志，你会发现真正查库只发生了一次！其余所有的 999 次统统被你的多级架构通过 L1 Caffeine 或 L2 Redis 挡下去了。");
        
        executorService.shutdown();
    }
}
