package com.hmdp;

import com.hmdp.service.IShopService;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import javax.annotation.Resource;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 真实场景模拟测试：模拟普通Key遇到突发流量，自动平滑升级为热点Key的超进化全过程！
 */
@Slf4j
@SpringBootTest
public class DynamicHotKeyTransitionTest {

    @Resource
    private IShopService shopService;

    private static final int THREAD_COUNT = 50;
    private static final int REQUESTS_PER_THREAD = 1000;
    // 输出文件路径（项目根目录）
    private static final String LOG_FILE = "dynamic_hotkey_transition.log";
    AtomicInteger completedCount = new AtomicInteger(0);
    // 用于记录每 100ms 区间内的处理速度
    private static final int TOTAL_REQUESTS = THREAD_COUNT * REQUESTS_PER_THREAD;
    CountDownLatch latch = new CountDownLatch(TOTAL_REQUESTS);

    @Test
    void simulateRealWorldTrafficSpike() throws InterruptedException {
        // 初始化清空文件
        clearLogFile();

        // 写入开头标题
        writeToFile("===============================================================\n");
        writeToFile("🌪 开始模拟真实突发流量：粉丝收到推送，瞬间大量涌入查看店铺详情\n");
        writeToFile("流量预设：前 500 个请求触发自动升级，后续 49500 个请求全部被打入本地缓存\n");
        writeToFile("===============================================================\n\n");

        log.info("===============================================================");
        log.info("🌪 开始模拟真实突发流量：粉丝收到推送，瞬间大量涌入查看店铺详情");
        log.info("流量预设：前 500 个请求触发自动升级，后续 49500 个请求全部被打入本地缓存");
        log.info("===============================================================\n");

        final Long shopId = 5L;

        // 预热：让 Redis 里有数据，避免数据库建连干扰我们观察 Redis -> Caffeine 的转换
        shopService.queryById(shopId);

        // 启动一个后台监控线程，每 100 毫秒打印一次 QPS 吞吐量
        Thread monitor = new Thread(() -> {
            try {
                while (latch.getCount() > 0) {
                    Thread.sleep(100);
                    long now = System.currentTimeMillis();
                    int count = completedCount.getAndSet(0);
                    String monitorLog = "📊 监控中心 | 过去 100ms 吞吐量: " + count + " 次请求\n";
                    // 控制台 + 文件双输出
                    log.info("📊 监控中心 | 过去 100ms 吞吐量: {} 次请求", count);
                    writeToFile(monitorLog);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        monitor.start();

        String startLog = "🚀 流量洪峰瞬间抵达！开始处理 " + TOTAL_REQUESTS + " 次并发请求...\n";
        log.info("🚀 流量洪峰瞬间抵达！开始处理 {} 次并发请求...", TOTAL_REQUESTS);
        writeToFile(startLog);

        runLoadTest("{50} 线程，同一时间发送 {1000} 请求", shopId);

        // // 瞬间发起 50,000 次请求
        // for (int i = 0; i < TOTAL_REQUESTS; i++) {
        // executor.submit(() -> {
        // try {
        // shopService.queryById(shopId);
        // } finally {
        // completedCount.incrementAndGet();
        // latch.countDown();
        // }
        // });
        // }
        // long startTime = System.currentTimeMillis();
        // start.countDown();

        // latch.await();
        // long endTime = System.currentTimeMillis();

        // executor.shutdown();
        monitor.interrupt();
    }

    /**
     * 清空日志文件（测试开始时）
     */
    private void clearLogFile() {
        try (FileWriter fw = new FileWriter(LOG_FILE);
                PrintWriter pw = new PrintWriter(fw)) {
            pw.print("");
        } catch (IOException e) {
            log.error("清空日志文件失败", e);
        }
    }

    /**
     * 线程安全写入文件
     */
    private synchronized void writeToFile(String content) {
        try (FileWriter fw = new FileWriter(LOG_FILE, true);
                PrintWriter pw = new PrintWriter(fw)) {
            pw.write(content);
        } catch (IOException e) {
            log.error("写入日志文件失败", e);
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
                        try {
                            shopService.queryById(targetShopId);
                        } catch (Exception e) {
                            // TODO: handle exception
                        } finally {
                            completedCount.incrementAndGet();
                            latch.countDown();
                        }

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

        writeFinishLog(startTime, endTime, THREAD_COUNT * REQUESTS_PER_THREAD);

        return endTime - startTime;
    }

    private void writeFinishLog(long startTime, long endTime, long total_request) {
        // 写入结束结果
        String endLog = "\n===============================================================\n" +
                "🎯 压测圆满结束！\n" +
                "总耗时: " + (endTime - startTime) + " 毫秒\n" +
                "平均 QPS (每秒完全处理请求数): " + (total_request * 1000L) / (endTime - startTime) + "\n" +
                "===============================================================\n" +
                "💡 过程复盘观察指南：\n" +
                "1. 注意观察最早期的日志，起初只有普通的请求。\n" +
                "2. 当请求数打破阈值时，必定会有一句 '检测到 🔥Hot Key' 迸发出来！\n" +
                "3. 紧接着，吞吐量会发生几何倍数的【恐怖激增】！这就是本地缓存的架构魅力。\n";

        log.info("\n===============================================================");
        log.info("🎯 压测圆满结束！");
        log.info("总耗时: {} 毫秒", (endTime - startTime));
        log.info("平均 QPS (每秒完全处理请求数): {}", (total_request * 1000L) / (endTime - startTime));
        log.info("===============================================================");
        log.info("💡 过程复盘观察指南：");
        log.info("1. 注意观察最早期的日志，起初只有普通的请求。");
        log.info("2. 当请求数打破阈值时，必定会有一句 '检测到 🔥Hot Key' 迸发出来！");
        log.info(
                "3. 紧接着，请观察 📊 监控中心的吞吐量。在这个转换点之后，由于摆脱了 Redis 的网络 I/O 而切入 Caffeine 本地内存，你能看到 100ms 内的吞吐量发生几何倍数的【恐怖激增】！这就是架构魅力所在。");

        writeToFile(endLog);
    }
}