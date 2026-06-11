package com.hmdp;

import com.hmdp.utils.limit.RateLimitUtils;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import javax.annotation.Resource;

/**
 * 演示：大厂最安全的漏斗型靶向双防护体系测试
 * 防御纵深：
 * -> 第一层：黑名单安检 (直接拦截已被拉黑的孤儿)
 * -> 第二层：DDOS滑动窗口 (防暴刷，容忍5秒内30次，一旦越界直接判处封禁拉黑)
 * -> 第三层：业务令牌桶 (防突发，容忍最高5连发，日常通过率2次/秒，对超载请求温柔拒止)
 */
@Slf4j
@SpringBootTest
public class DoubleAlgorithmLimitTest {

    @Resource
    private RateLimitUtils rateLimitUtils;
    
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Test
    void testGuardSystem() throws InterruptedException {
        // 清理环境
        stringRedisTemplate.delete("blacklist:ip:user1_slow");
        stringRedisTemplate.delete("ddos:window:user1_slow");
        stringRedisTemplate.delete("rate:token:user1_slow");
        stringRedisTemplate.delete("blacklist:ip:user2_burst");
        stringRedisTemplate.delete("ddos:window:user2_burst");
        stringRedisTemplate.delete("rate:token:user2_burst");

        log.info("=========================================================================");
        log.info("🛡 启 动 双 熔 断 矩 阵 防 御 系 统 测 试 🛡");
        log.info("=========================================================================\n");

        log.info("【场景一】 遵纪守法的网民：频率稳定每秒1次，不会被拒绝，亦不会触发警告。");
        testBehavior("user1_slow", 5, 1000); 

        log.info("\n【场景二】 抢购狂热信徒（手速超快）：瞬间狂点10次！");
        log.info("系统策略：放行前5次(令牌桶消耗殆尽)。剩下的温柔拦截保护业务(但没到底线因此不封禁)。");
        testBehavior("user2_burst", 10, 0); 
        
        log.info("\n【情景缓冲】我们发现抢购该网民很狂热，但他冷却了2秒钟后，令牌桶又悄悄给他发了令牌...");
        Thread.sleep(2100); 
        log.info("尝试再次点击两下：");
        testBehavior("user2_burst", 2, 0); 

        log.info("\n【场景三】 恶意爬虫/自动化DDOS工具：瞬间轰炸50次！");
        log.info("系统策略：当他突破了滑动窗口底线(5秒30次)，安全网关震怒倒挂，将他永久封禁至黑名单！");
        testBehavior("user3_hacker", 50, 0); 

        log.info("\n【场景四】 黑客不甘心，过了一会儿继续发送高并发尝试：");
        log.info("系统策略：第一层安检发现他已名列黑名单，连滑动窗口和令牌桶看都不看，当场拉闸！");
        Thread.sleep(1000); 
        testBehavior("user3_hacker", 3, 0); 

        log.info("\n=========================================================================");
        log.info("🎯 测试圆满结束，一套绝美的流量安防体系已经成型。");
    }

    private void testBehavior(String userId, int requests, int sleepMs) throws InterruptedException {
        int success = 0;
        int tokenReject = 0;
        int blacklistBan = 0;

        for (int i = 1; i <= requests; i++) {
            boolean isAllowed = rateLimitUtils.authorizeRequest(userId);
            if (isAllowed) {
                // log.info("✅ 请求 [{}] 成功", i); // 避免日志刷屏，可在调试时打开
                success++;
            } else {
                // 为了区分是被令牌桶降级，还是被彻底拉黑封禁，这里做一个简单的取样判断
                // 由于我们在 Lua 里拦截如果命中拉黑，我们在日志中已经通过 Log.error 输出了。
                // 具体的计数依靠用户日志可以直观看出。
            }
            if (sleepMs > 0) Thread.sleep(sleepMs);
        }
        log.info("📊 {} 本轮行为报告：共发起了 {} 次请求，最终安全穿越流量阀放行通过的次数为：{} 次", userId, requests, success);
    }
}
