package com.hmdp.utils.limit;

import com.hmdp.dto.Result;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.servlet.http.HttpServletRequest;

/**
 * 分布式双算法限流切面
 * 自动拦截带有 @RateLimit 注解的方法，根据其配置的策略类型做相应限流
 */
@Slf4j
@Component
@Aspect
public class RateLimitAspect {

    private final RateLimitUtils rateLimitUtils;

    public RateLimitAspect(RateLimitUtils rateLimitUtils) {
        this.rateLimitUtils = rateLimitUtils;
    }

    @Around("@annotation(rateLimit)")
    public Object doRateLimit(ProceedingJoinPoint joinPoint, RateLimit rateLimit) throws Throwable {
        // 1. 获取当前请求上下文
        ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            // 非 Web 上下文环境调用，直接放行（比如内部定时任务调用）
            return joinPoint.proceed();
        }
        HttpServletRequest request = attributes.getRequest();
        
        // 2. 提取限流维度标识：客户端标识 (IP)
        String clientIp = getClientIp(request);
        // 如果想把限流粒度细化到 "每个IP访问某个特定接口"，在键值中可以加上方法名签名
        // String limitKey = clientIp + ":" + joinPoint.getSignature().toShortString();
        // 这里为了迎合全局黑名单防刷封禁逻辑，我们以 IP 自身作为核心维度
        String limitKey = clientIp;

        // 3. 校验防线一：滑动窗口黑名单防刷 (仅当策略要求时)
        if (rateLimit.policy() == LimitPolicy.SLIDING_WINDOW || rateLimit.policy() == LimitPolicy.BOTH) {
            boolean passWindow = rateLimitUtils.checkSlidingWindow(
                    limitKey,
                    rateLimit.windowMs(),
                    rateLimit.windowMaxRequests(),
                    rateLimit.banDurationMs()
            );
            if (!passWindow) {
                return generateRejectResponse(joinPoint, "您当前的行为涉嫌恶意暴刷，系统已触发暂时的限制！");
            }
        }

        // 4. 校验防线二：令牌桶平滑限流 (仅当策略要求时)
        if (rateLimit.policy() == LimitPolicy.TOKEN_BUCKET || rateLimit.policy() == LimitPolicy.BOTH) {
            boolean passBucket = rateLimitUtils.checkTokenBucket(
                    limitKey,
                    rateLimit.bucketCapacity(),
                    rateLimit.bucketFillRate()
            );
            if (!passBucket) {
                return generateRejectResponse(joinPoint, "系统此刻非常繁忙，请稍等片刻再试！");
            }
        }

        // 5. 安检全部通过，放行执行业务逻辑
        return joinPoint.proceed();
    }

    /**
     * 根据方法原本的返回值类型，动态生成恰当的报错拦截信息
     */
    private Object generateRejectResponse(ProceedingJoinPoint joinPoint, String msg) {
        // 如果原本 Controller 的接口返回的就是 Result 实体类，就直接友好包裹返回
        if (joinPoint.getSignature().toString().contains("Result ")) {
            return Result.fail(msg);
        }
        // 如果返回的是其他对象或者基本数据类型，直接向全局异常处理器抛出 RuntimeException
        throw new RuntimeException("【流量卫兵拦截】" + msg);
    }

    /**
     * 获取真实客户端 IP，防止代理或反向代理篡改
     */
    private String getClientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Forwarded-For");
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getHeader("Proxy-Client-IP");
        }
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getHeader("WL-Proxy-Client-IP");
        }
        if (ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip)) {
            ip = request.getRemoteAddr();
        }
        // 多个代理的情况，第一个IP为客户端真实IP
        if (ip != null && ip.indexOf(",") > 0) {
            ip = ip.substring(0, ip.indexOf(","));
        }
        return ip;
    }
}
