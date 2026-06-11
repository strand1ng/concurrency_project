package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.cache.CacheFacade;
import com.hmdp.cache.CacheOptions;
import com.hmdp.cache.strategy.ReadThroughStrategy;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.Shop;
import com.hmdp.entity.SubscribeVoucher;
import com.hmdp.entity.Voucher;
import com.hmdp.mapper.SubscribeVoucherMapper;
import com.hmdp.mapper.VoucherMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.SeckillVoucherRedisSyncService;
import com.hmdp.service.IVoucherService;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.kafka.KafkaConsumerCommitHelper;
import com.hmdp.utils.kafka.KafkaMessageExceptions;
import com.hmdp.utils.kafka.KafkaRetryLevel;
import com.hmdp.utils.kafka.KafkaRetryRouter;
import com.hmdp.interfaces.context.ContextScopeItemMention;
import com.hmdp.utils.kafka.KafkaTopics;
import com.hmdp.utils.kafka.ReliableKafkaMessage;
import com.hmdp.utils.kafka.OutboxEventPublisher;

import lombok.extern.slf4j.Slf4j;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.checkerframework.checker.units.qual.m;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collector;
import java.util.stream.Collectors;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

import com.hmdp.dto.UserDTO;
import com.hmdp.utils.UserHolder;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.kafka.annotation.KafkaListener;
import cn.hutool.json.JSONUtil;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import static com.hmdp.utils.RedisConstants.*;

@Slf4j
@Service
public class VoucherServiceImpl extends ServiceImpl<VoucherMapper, Voucher> implements IVoucherService {

    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private SeckillVoucherRedisSyncService seckillVoucherRedisSyncService;
    @Resource
    private OutboxEventPublisher outboxEventPublisher;
    @Resource
    private KafkaRetryRouter kafkaRetryRouter;
    @Resource
    private SubscribeVoucherMapper subscribeVoucherMapper;
    @Resource
    private CacheFacade cacheFacade;

    @Override
    public Result queryVoucherOfShop(Long shopId) {
        String key = RedisConstants.CACHE_VOUCHER_KEY + shopId;
        List<Voucher> vouchers = queryWithMultiLevelCache(key, shopId);
        return Result.ok(vouchers);
    }

    private List<Voucher> queryWithMultiLevelCache(String key, Long shopId) {
        String json = stringRedisTemplate.opsForValue().get(key);
        if (json != null && !json.isEmpty()) {
            return cn.hutool.json.JSONUtil.toList(json, Voucher.class);
        }
        List<Voucher> vouchers = getBaseMapper().queryVoucherOfShop(shopId);
        if (vouchers != null && !vouchers.isEmpty()) {
            stringRedisTemplate.opsForValue().set(key, cn.hutool.json.JSONUtil.toJsonStr(vouchers), 30L,
                    java.util.concurrent.TimeUnit.MINUTES);
        }
        return vouchers;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void addSeckillVoucher(Voucher voucher) {
        // 保存优惠券
        save(voucher);
        log.info("voucher Id {}:", voucher.getId());
        // 保存秒杀信息
        SeckillVoucher seckillVoucher = new SeckillVoucher();
        seckillVoucher.setVoucherId(voucher.getId());
        seckillVoucher.setStock(voucher.getStock());
        seckillVoucher.setBeginTime(voucher.getBeginTime());
        seckillVoucher.setEndTime(voucher.getEndTime());
        seckillVoucherService.save(seckillVoucher);
        // 保存秒杀库存的到redis
        // 秒杀券的ttl应该设置为活动结束时间 - 当前时间，但这里为了方便就不设置ttl了
        seckillVoucherRedisSyncService.syncStockToRedis(voucher.getId(), voucher.getStock(), "voucherService");
    }

    @Override
    public Result subscribeVoucher(Long voucherId) {
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            log.warn("【订阅失败】未登录用户尝试订阅优惠券: {}", voucherId);
            return Result.fail("未登录");
        }
        Long userId = user.getId();

        // 模拟获取VIP等级（实际应查库）
        long vipLevel = userId % 5;

        // 核心：优先级调度算法，Score = (VIP权重 * 10^10) + 剩余时间倒排
        long futureTime = 4070908800L; // 2099年时间戳
        long currentTime = System.currentTimeMillis() / 1000;
        long score = (vipLevel * 10_000_000_000L) + (futureTime - currentTime);

        // 1. MySQL 异步/同步落库 (略，演示 Redis 核心控制流程)

        String zsetKey = "reservation:" + voucherId;

        Double exists = stringRedisTemplate.opsForZSet().score(zsetKey, String.valueOf(userId));
        if(exists != null) {
            stringRedisTemplate.opsForZSet().remove(zsetKey, String.valueOf(userId));
            return Result.ok("取消订阅成功");
        }
        // 1. 构建预约记录
        SubscribeVoucher subscribe = new SubscribeVoucher();
        subscribe.setUserId(userId);
        subscribe.setVoucherId(voucherId);
        subscribe.setVipLevel(vipLevel);
        subscribe.setScore(score);

        // 2. 插入数据库（自动填充时间+逻辑删除）
        subscribeVoucherMapper.insert(subscribe);
        log.info("【订阅核心链路】用户 {} 发起订阅优惠券 {} -> 解析VIP等级为: {}, 分配优先级Score: {}", userId, voucherId, vipLevel, score);

        // 2. 数据进入 Redis 优先级队列 (ZSet)
        stringRedisTemplate.opsForZSet().add(zsetKey, userId.toString(), score);

        log.info("【订阅核心链路】成功推入 Redis 延迟优先级队列 (Key: {}, Member: {}, Score: {})", zsetKey, userId, score);

        return Result.ok("订阅成功");
    }

    @Override
    public Result triggerVoucherNotification(Long voucherId, Integer limit) {
        String zsetKey = "coupon_sub:" + voucherId;
        log.info("【通知调度链路】启动优惠券 {} 的库存回流/到券提醒通知触发任务，计划唤醒最大人数: {}", voucherId, limit);

        // 1. ZPOPMAX 原子性批量弹出，解决惊群效应，避免多次拉取到同样的数据
        Set<ZSetOperations.TypedTuple<String>> poppedUsers = stringRedisTemplate.opsForZSet().popMax(zsetKey, limit);
        if (poppedUsers == null || poppedUsers.isEmpty()) {
            log.info("【通知调度链路】优惠券 {} ZSet中无待通知的订阅用户，调度结束", voucherId);
            return Result.ok("无待通知用户");
        }

        log.info("【通知调度链路】成功通过 ZPOPMAX 弹出 {} 名最高优先级的订阅用户", poppedUsers.size());

        String today = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        int notifyCount = 0;

        for (ZSetOperations.TypedTuple<String> tuple : poppedUsers) {
            String userIdStr = tuple.getValue();
            Double score = tuple.getScore();
            log.debug("  -> 正在处理用户 {}, 其优先级得分为: {}", userIdStr, score);

            // 2. 第一级防护：业务层去重 (防止同一券对同一用户重复发)
            String notifyKey = "notify:" + voucherId + ":" + userIdStr;
            Boolean isFirstNotify = stringRedisTemplate.opsForValue().setIfAbsent(notifyKey, "1", 7,
                    java.util.concurrent.TimeUnit.DAYS);
            if (Boolean.FALSE.equals(isFirstNotify)) {
                log.info("【通知调度链路-去重拦截】业务层防刷拦截 -> 用户 {} 在近7天内已收到过优惠券 {} 的通知", userIdStr, voucherId);
                continue;
            }

            // 3. 第二级防护：全局通知控频 (限制每个用户每天接收营销通知的上限)
            String userCountKey = "user_notify_count:" + userIdStr + ":" + today;
            Long currentCount = stringRedisTemplate.opsForValue().increment(userCountKey);
            if (currentCount != null && currentCount == 1) {
                stringRedisTemplate.expire(userCountKey, 1, java.util.concurrent.TimeUnit.DAYS);
            }
            if (currentCount != null && currentCount > 3) {
                log.warn("【通知调度链路-频控拦截】全局触达拦截 -> 用户 {} 今日营销通知次数已达上限 ({}/3)，本次通知将被静默丢弃", userIdStr, currentCount);
                continue;
            }

            // 4. 发送到通知 Kafka MQ 真正执行触达
            Map<String, Object> messageBody = new HashMap<>();
            messageBody.put("userId", userIdStr);
            messageBody.put("voucherId", voucherId);
            messageBody.put("score", score);
            String businessId = "voucher-notify:" + voucherId + ":" + userIdStr;
            messageBody.put("timestamp", System.currentTimeMillis());
            messageBody.put("businessId", businessId);
            String businessKey = "voucher-notify:" + voucherId + ":" + userIdStr;
            outboxEventPublisher.publish(
                    KafkaTopics.VOUCHER_NOTIFY,
                    businessId,
                    businessKey,
                    "VOUCHER_NOTIFY",
                    messageBody);

            log.info("【通知调度链路-成功下发】>>> 消息已可靠投递至 Kafka Topic ({}), businessKey={}",
                    KafkaTopics.VOUCHER_NOTIFY, businessKey);
            notifyCount++;
        }

        log.info("【通知调度链路】调度执行完毕！本次计划拉取: {}, 实际弹出: {}, 经过安全过滤后最终成功下发 MQ: {} 人", limit, poppedUsers.size(), notifyCount);
        return Result.ok("成功调度 " + notifyCount + " 名用户的通知发送");
    }

    /**
     * 【核心事件驱动】监听库存回流事件 (如取消订单、退款导致的库存增加)
     * 避免惊群效应：根据回流的库存数量，按比例梯次唤醒订阅用户
     */
    @Override
    public Result publishVoucherStockRefillEvent(Long voucherId, Integer refilledStock, Long delaySeconds) {
        if (refilledStock == null || refilledStock <= 0) {
            return Result.fail("回流库存必须大于0");
        }

        Map<String, Object> payload = new HashMap<>();
        payload.put("voucherId", voucherId);
        payload.put("refilledStock", refilledStock);
        payload.put("timestamp", System.currentTimeMillis());
        payload.put("businessId", "voucher-refill:" + voucherId + ":" + System.currentTimeMillis());

        String businessId = String.valueOf(payload.get("businessId"));
        String businessKey = businessId;
        if (delaySeconds != null && delaySeconds > 0) {
            KafkaRetryLevel retryLevel = delaySeconds <= 10 ? KafkaRetryLevel.RETRY_10S
                    : (delaySeconds <= 30 ? KafkaRetryLevel.RETRY_30S : KafkaRetryLevel.RETRY_1M);
            ReliableKafkaMessage delayedMessage = ReliableKafkaMessage.builder()
                    .msgId(cn.hutool.core.util.IdUtil.fastSimpleUUID())
                    .businessId(businessId)
                    .messageKey(businessKey)
                    .eventType("VOUCHER_STOCK_REFILL")
                    .originalTopic(KafkaTopics.VOUCHER_STOCK_REFILL)
                    .retryCount(0)
                    .maxRetryCount(5)
                    .nextDeliverAt(System.currentTimeMillis() + delaySeconds * 1000)
                    .payload(payload)
                    .createdAt(System.currentTimeMillis())
                    .build();
            outboxEventPublisher.publishRaw(retryLevel.getTopic(), businessKey, delayedMessage);
            return Result.ok("库存回流事件已入发件箱并进入延迟重试Topic");
        }

        outboxEventPublisher.publish(
                KafkaTopics.VOUCHER_STOCK_REFILL,
                businessId,
                businessKey,
                "VOUCHER_STOCK_REFILL",
                payload);
        return Result.ok("库存回流事件已入发件箱");
    }

    @KafkaListener(topics = KafkaTopics.VOUCHER_STOCK_REFILL, groupId = "voucher-notify-group", containerFactory = "kafkaListenerContainerFactory")
    public void onVoucherStockRefill(ConsumerRecord<String, String> record, Consumer<String, String> consumer) {
        ReliableKafkaMessage message = JSONUtil.toBean(record.value(), ReliableKafkaMessage.class);
        String consumedKey = "kafka:consumed:" + message.getBusinessId();
        try {
            Boolean firstConsume = stringRedisTemplate.opsForValue()
                    .setIfAbsent(consumedKey, "1", 86400, java.util.concurrent.TimeUnit.SECONDS);
            if (Boolean.FALSE.equals(firstConsume)) {
                KafkaConsumerCommitHelper.commit(consumer, record);
                return;
            }
            log.info("【库存回流事件】接收到库存补充 MQ 消息: {}", record.value());
            cn.hutool.json.JSONObject payload = JSONUtil.parseObj(message.getPayload());
            Long voucherId = payload.getLong("voucherId");
            Integer refilledStock = payload.getInt("refilledStock");

            if (voucherId == null || refilledStock == null || refilledStock <= 0) {
                throw new KafkaMessageExceptions.BizException("库存回流消息格式错误");
            }

            int notifyCoefficient = 10;
            int notifyLimit = refilledStock * notifyCoefficient;

            log.info("【库存回流事件】优惠券 {} 回流了 {} 个库存。按 1:{} 的系数，计划唤醒 {} 名订阅用户",
                    voucherId, refilledStock, notifyCoefficient, notifyLimit);

            this.triggerVoucherNotification(voucherId, notifyLimit);
            KafkaConsumerCommitHelper.commit(consumer, record);
        } catch (KafkaMessageExceptions.BizException e) {
            kafkaRetryRouter.routeAudit(message, message.getPayload(), e.getMessage());
            KafkaConsumerCommitHelper.commit(consumer, record);
        } catch (Exception e) {
            stringRedisTemplate.delete(consumedKey);
            log.error("【库存回流事件】消费库存补充消息失败", e);
            kafkaRetryRouter.routeRetry(message, message.getPayload());
            KafkaConsumerCommitHelper.commit(consumer, record);
        }
    }

    @KafkaListener(topics = KafkaTopics.SECKILL_RESERVATION_PREHEAT, groupId = "voucher-reservation-preheat-group", containerFactory = "kafkaListenerContainerFactory")
    public void onVoucherReservationPreheat(ConsumerRecord<String, String> record, Consumer<String, String> consumer) {
        ReliableKafkaMessage message = JSONUtil.toBean(record.value(), ReliableKafkaMessage.class);
        String consumedKey = "kafka:consumed:" + message.getBusinessId();
        try {
            Boolean firstConsume = stringRedisTemplate.opsForValue()
                    .setIfAbsent(consumedKey, "1", 86400, java.util.concurrent.TimeUnit.SECONDS);
            if (Boolean.FALSE.equals(firstConsume)) {
                KafkaConsumerCommitHelper.commit(consumer, record);
                return;
            }
            log.info("【 voucher reservation preheat 事件】接收到预热 MQ 消息: {}", record.value());

            cn.hutool.json.JSONObject payload = JSONUtil.parseObj(message.getPayload());
            Long voucherId = payload.getLong("voucherId");
            List<Long> userIdList = JSONUtil.toList(payload.getJSONArray("userIdList"), Long.class);

            if (voucherId == null) {
                throw new KafkaMessageExceptions.BizException("预热消息缺少voucherId");
            }
            if (userIdList == null || userIdList.isEmpty()) {
                log.info("【 voucher reservation preheat 事件】预热消息没有待写入用户, voucherId={}", voucherId);
                KafkaConsumerCommitHelper.commit(consumer, record);
                return;
            }

            // 对封装的每个userId写入 Redis seckill:eligible:{voucherId}
            String redisKey = "seckill:eligible:" + voucherId;
            for (Long userId : userIdList) {
                stringRedisTemplate.opsForSet().add(redisKey, userId.toString());
            }
            
            log.info("【 voucher reservation preheat 事件】成功将 {} 个用户ID写入Redis key: {}", userIdList.size(), redisKey);
            
            KafkaConsumerCommitHelper.commit(consumer, record);
        } catch (KafkaMessageExceptions.BizException e) {
            kafkaRetryRouter.routeAudit(message, message.getPayload(), e.getMessage());
            KafkaConsumerCommitHelper.commit(consumer, record);
        } catch (Exception e) {
            stringRedisTemplate.delete(consumedKey);
            log.error("【 voucher reservation preheat 事件】消费预热消息失败", e);
            kafkaRetryRouter.routeRetry(message, message.getPayload());
            KafkaConsumerCommitHelper.commit(consumer, record);
        }
    }

    // @Override
    // public Result reserveVoucher(Long voucherId) {
    // // 检验参数合法性
    // if(voucherId == null ) {
    // return Result.fail("vocuherId is null");
    // }
    // Voucher voucher = getById(voucherId);
    // if(voucher == null) {
    // return Result.fail("voucher not exist");
    // }

    // return Result.ok("");
    // }

    @ContextScopeItemMention(
            scope = "voucher-reservation",
            item = "userIdList",
            topic = KafkaTopics.SECKILL_RESERVATION_PREHEAT,
            eventType = "VOUCHER_RESERVATION_PREHEAT",
            redisKeyTemplate = "seckill:eligible:{voucherId}"
    )
    @Override
    public Result preheatVoucherReservations(Long voucherId, Integer limit) {
        // 检验参数合法性
        if (voucherId == null) {
            return Result.fail("vocuherId is null");
        }
        Voucher voucher = getById(voucherId);
        if (voucher == null) {
            return Result.fail("voucher not exist");
        }
        if (limit == null || limit <= 0) {
            return Result.fail("limit must be greater than 0");
        }

        String reservationKey = SECKILL_RESERVATION + voucherId;
        Set<TypedTuple<String>> typedTupleSet = stringRedisTemplate.opsForZSet().popMax(reservationKey, limit * 2);
        if (typedTupleSet == null || typedTupleSet.isEmpty()) {
            return Result.ok("没有可预热的预约用户");
        }

        List<TypedTuple<String>> totalList = new ArrayList<>(typedTupleSet);
        int retainCount = (totalList.size() * 3) / 4;
        if (retainCount <= 0) {
            retainCount = Math.min(totalList.size(), limit);
        }

        List<TypedTuple<String>> finalList = totalList.stream()
            .limit(retainCount)
            .collect(Collectors.toList());
        List<TypedTuple<String>> droppedList = totalList.stream()
            .skip(retainCount)
            .collect(Collectors.toList());
        List<Long> userIdList = totalList.stream()
            .map(TypedTuple::getValue)
            .map(Long::valueOf)
            .collect(Collectors.toList());

        // for (TypedTuple<String> tuple : droppedList) {
        //     if (tuple.getValue() != null && tuple.getScore() != null) {
        //         stringRedisTemplate.opsForZSet().add(reservationKey, tuple.getValue(), tuple.getScore());
        //     }
        // }

        // log.info("这里进行过滤，过滤细节省略，候选用户 {} 人，保留 {} 人，回补 {} 人",
        //         totalList.size(), finalList.size(), droppedList.size());

        String businessId = "voucher-preheat:" + voucherId + ":" + System.currentTimeMillis();
        Map<String, Object> payload = new HashMap<>();
        payload.put("voucherId", voucherId);
        payload.put("userIdList", userIdList);
        payload.put("selectedCount", userIdList.size());
        outboxEventPublisher.publish(
                KafkaTopics.SECKILL_RESERVATION_PREHEAT,
                businessId,
                "voucher-preheat:" + voucherId,
                "VOUCHER_RESERVATION_PREHEAT",
                payload);

        return Result.ok("预热消息已入发件箱，待预热用户数：" + userIdList.size());
    }

    @Override
    public Result queryNotifyStatus(String businessId) {
        return Result.ok();
    }

    // 如果秒杀持续 2 小时
    CacheOptions SECKILL_VOUCHER_CACHE = CacheOptions.builder()
        .redisTtl(30, TimeUnit.MINUTES)        // 物理 TTL，长于逻辑过期即可
        .enableLogicalExpire(true)
        .logicalExpireSeconds(7200L)            // = 秒杀时长，数据不变就不重建
        .enableBreakdownGuard(true)
        .build();


    @Override
    public Result queryVoucherOfShopWithCache(Long shopId) {
        List<Voucher> vouchers = cacheFacade.get(
            CACHE_VOUCHER_KEY, shopId, List.class,
            id -> getBaseMapper().queryVoucherOfShop(id),
            SECKILL_VOUCHER_CACHE);
        return Result.ok(vouchers);
    }

}
