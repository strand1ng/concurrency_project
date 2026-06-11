package com.hmdp;

import com.hmdp.service.IShopService;
import com.hmdp.utils.HotKeyDetector;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.annotation.DirtiesContext;

import javax.annotation.Resource;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@Slf4j
@SpringBootTest
@DirtiesContext
class HotKeyVsNormalKeyTest {

    @Resource
    private IShopService shopService;

    @MockBean
    private HotKeyDetector hotKeyDetector;

    private static final int THREAD_COUNT = 50;
    private static final int REQUESTS_PER_THREAD = 1000;
    // 结果输出文件路径（项目根目录生成）
    private static final String RESULT_FILE = "hotkey_performance_result_3.txt";

    @Test
    void comparePerformance() throws InterruptedException {
        // 1. 构建结果字符串
        StringBuilder result = new StringBuilder();
        result.append("==========================================================================\n");
        result.append("🔥 终极压测：普通Key (纯Redis) vs 热点Key (本地Caffeine) 🔥\n");
        result.append("总计线程数: ").append(THREAD_COUNT).append("，每个线程请求数: ").append(REQUESTS_PER_THREAD).append("\n");
        result.append("总压测量: ").append(THREAD_COUNT * REQUESTS_PER_THREAD).append(" 次\n");
        result.append("==========================================================================\n\n");

        // 测试普通Key
        when(hotKeyDetector.isHotKey("cache:shop:1")).thenReturn(false);
        shopService.queryById(1L);
        long normalKeyTime = runLoadTest("【普通Key (走 Redis)】", 1L);
        result.append("👉 普通Key (Redis) 耗时：").append(normalKeyTime).append(" 毫秒\n");

        // 测试热点Key
        when(hotKeyDetector.isHotKey("cache:shop:2")).thenReturn(true);
        shopService.queryById(2L);
        System.gc();
        long hotKeyTime = runLoadTest("【热点Key (走本地Caffeine)】", 2L);
        result.append("👉 热点Key (本地缓存) 耗时：").append(hotKeyTime).append(" 毫秒\n");

        // 计算性能倍数
        double multiple = (double) normalKeyTime / Math.max(1, hotKeyTime);
        result.append("\n🚀 性能对比：热点Key速度是普通Key的 ").append(String.format("%.2f", multiple)).append(" 倍！\n");
        result.append("✅ 结论：本地缓存抗热点性能碾压Redis，彻底保护中间件\n");
        result.append("=======================================================================\n");

        // 2. 控制台打印
        log.info(result.toString());

        // 3. 【核心】写入文件
        writeResultToFile(result.toString());
    }

    /**
     * 将压测结果写入文件
     */
    private void writeResultToFile(String content) {
        try (FileWriter fw = new FileWriter(RESULT_FILE);
                PrintWriter pw = new PrintWriter(fw)) {
            pw.write(content);
            log.info("✅ 压测结果已写入文件：{}", RESULT_FILE);
        } catch (IOException e) {
            log.error("❌ 文件写入失败", e);
        }
    }

    /**
     * 并发压测工具方法
     */
    private long runLoadTest(String testName, Long targetShopId) throws InterruptedException {
        ExecutorService executorService = Executors.newFixedThreadPool(THREAD_COUNT);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch finishLatch = new CountDownLatch(THREAD_COUNT);

        log.info(">> 开始准备执行压测 {} ...", testName);

        for (int i = 0; i < THREAD_COUNT; i++) {
            executorService.submit(() -> {
                try {
                    startLatch.await();
                    for (int j = 0; j < REQUESTS_PER_THREAD; j++) {
                        shopService.queryById(targetShopId);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    finishLatch.countDown();
                }
            });
        }

        long startTime = System.currentTimeMillis();
        startLatch.countDown();
        finishLatch.await();
        long endTime = System.currentTimeMillis();

        executorService.shutdown();
        return endTime - startTime;
    }
}