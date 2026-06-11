package com.hmdp.service.impl;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.OrderStatus;
import com.hmdp.entity.PayStatus;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.interfaces.KafkaIdempotent;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderKafkaService;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import com.hmdp.utils.kafka.KafkaConsumerCommitHelper;
import com.hmdp.utils.kafka.KafkaMessageExceptions;
import com.hmdp.utils.kafka.KafkaRetryRouter;
import com.hmdp.utils.kafka.KafkaTopics;
import com.hmdp.utils.kafka.ReliableKafkaMessage;
import com.hmdp.utils.kafka.OutboxEventPublisher;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.dao.DuplicateKeyException;

import javax.annotation.Resource;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.SECKILL_STOCK_KEY;

@Service
@Slf4j
public class VoucherOrderKafkaServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderKafkaService {

    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private RedisIdWorker redisIdWorker;
    @Resource
    private RedissonClient redissonClient;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private OutboxEventPublisher outboxEventPublisher;
    @Resource
    private KafkaRetryRouter kafkaRetryRouter;

    @Resource
    @Lazy
    private IVoucherOrderKafkaService voucherOrderKafkaService;

    private static final DefaultRedisScript<Long> SECKILL_KAFKA_SCRIPT;
    private static final DefaultRedisScript<Long> SECKILL_KAFKA_ROLLBACK_SCRIPT;
    private static final long CONSUME_IDEMPOTENT_TTL_SECONDS = 86400L;

    static {
        SECKILL_KAFKA_SCRIPT = new DefaultRedisScript<>();
        SECKILL_KAFKA_SCRIPT.setLocation(new ClassPathResource("seckill_kafka.lua"));
        SECKILL_KAFKA_SCRIPT.setResultType(Long.class);

        SECKILL_KAFKA_ROLLBACK_SCRIPT = new DefaultRedisScript<>();
        SECKILL_KAFKA_ROLLBACK_SCRIPT.setLocation(new ClassPathResource("seckill_kafka_rollback.lua"));
        SECKILL_KAFKA_ROLLBACK_SCRIPT.setResultType(Long.class);
    }

    @Override
    public Result seckillVoucher(Long voucherId) {
        UserDTO user = UserHolder.getUser();
        Long orderId = redisIdWorker.nextId("order");

        log.info("Seckill Kafka request received, userId={}, voucherId={}, orderId={}", user.getId(), voucherId, orderId);
        Long res = stringRedisTemplate.execute(
                SECKILL_KAFKA_SCRIPT,
                Collections.emptyList(),
                voucherId.toString(),
                user.getId().toString(),
                orderId.toString()
        );

        int r = res != null ? res.intValue() : 1;
        if (r != 0) {
            log.warn("Seckill pre-check rejected, userId={}, voucherId={}, orderId={}, code={}",
                    user.getId(), voucherId, orderId, r);
            return Result.fail(r == 1 ? "库存不足" : "禁止重复下单");
        }
        log.info("Seckill reservation success, userId={}, voucherId={}, orderId={}", user.getId(), voucherId, orderId);

        // 成功，发送消息到 Kafka
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setVoucherId(voucherId);
        voucherOrder.setUserId(user.getId());
        voucherOrder.setId(orderId);

        String businessId = "seckill-order:" + orderId;
        try {
            outboxEventPublisher.publish(
                    KafkaTopics.SECKILL_ORDERS,
                    businessId,
                    businessId,
                    "SECKILL_ORDER_CREATED",
                    voucherOrder);
        } catch (Exception e) {
            rollbackSeckillReservation(voucherId, user.getId());
            log.error("Failed to save seckill outbox message, businessId={}", businessId, e);
            return Result.fail("系统繁忙，请稍后重试");
        }

        return Result.ok(orderId);
    }

    @KafkaIdempotent(key = "#json.getStr('businessId')", ttl = 86400)
    @KafkaListener(topics = KafkaTopics.SECKILL_ORDERS, groupId = "seckill-group",
        containerFactory = "kafkaListenerContainerFactory")
    public void onMessage(ConsumerRecord<String, String> record, Consumer<String, String> consumer) {
        ReliableKafkaMessage message = JSONUtil.toBean(record.value(), ReliableKafkaMessage.class);
        VoucherOrder voucherOrder = JSONUtil.toBean(JSONUtil.parseObj(message.getPayload()), VoucherOrder.class);
        log.info("Seckill consumer received message, businessId={}, topic={}, partition={}, offset={}",
                message.getBusinessId(), record.topic(), record.partition(), record.offset());
        try {
            handleVoucherOrder(voucherOrder);
            log.info("Seckill consumer business completed, businessId={}, orderId={}",
                    message.getBusinessId(), voucherOrder.getId());
            KafkaConsumerCommitHelper.commit(consumer, record);
        } catch (KafkaMessageExceptions.BizException e) {
            log.warn("Discard seckill order message, businessId={}, error={}",
                    message.getBusinessId(), e.getMessage());
            kafkaRetryRouter.routeAudit(message, voucherOrder, e.getMessage());
            KafkaConsumerCommitHelper.commit(consumer, record);
            throw e;
        } catch (Exception e) {
            logOrderDiagnostics("处理秒杀订单消息异常", record.value(), voucherOrder, e);
            kafkaRetryRouter.routeRetry(message, voucherOrder);
            throw new KafkaMessageExceptions.RetryableException("Seckill order processing failed", e);
        }
    }

    @KafkaIdempotent(key = "#json.getStr('businessId')", ttl = 86400)
    @KafkaListener(topics = KafkaTopics.ORDER_AUTO_REFUND, groupId = "voucher-order-refund-group",
            containerFactory = "kafkaListenerContainerFactory")
    public void onAutoRefund(ConsumerRecord<String, String> record, Consumer<String, String> consumer) {
        ReliableKafkaMessage message = JSONUtil.toBean(record.value(), ReliableKafkaMessage.class);
        try {
            cn.hutool.json.JSONObject payload = JSONUtil.parseObj(message.getPayload());
            Long orderId = payload.getLong("orderId");
            VoucherOrder order = getById(orderId);
            if (order == null) {
                throw new KafkaMessageExceptions.BizException("退款订单不存在");
            }
            if (order.getPayStatus() == PayStatus.FULLY_REFUNDED) {
                KafkaConsumerCommitHelper.commit(consumer, record);
                return;
            }
            if (order.getOrderStatus() != OrderStatus.CANCELED) {
                throw new KafkaMessageExceptions.BizException("当前订单未处于已取消状态，不能自动退款");
            }
            if (order.getPayStatus() != PayStatus.REFUNDING && order.getPayStatus() != PayStatus.UNPAID) {
                throw new KafkaMessageExceptions.BizException("当前支付状态不支持退款");
            }

            order.setPayStatus(PayStatus.REFUNDING);
            order.setPayTime(java.time.LocalDateTime.now());
            boolean updated1 = updateById(order);
            if (!updated1) {
                log.warn("Auto refund step1 optimistic lock conflict, orderId={}", orderId);
                throw new KafkaMessageExceptions.RetryableException("退款状态更新冲突");
            }
            log.info("Auto refund processing started, orderId={}", orderId);

            order.setPayStatus(PayStatus.FULLY_REFUNDED);
            order.setRefundTime(java.time.LocalDateTime.now());
            boolean updated2 = updateById(order);
            if (!updated2) {
                log.warn("Auto refund step2 optimistic lock conflict, orderId={}", orderId);
                throw new KafkaMessageExceptions.RetryableException("退款完成状态更新冲突");
            }
            log.info("Auto refund finished, orderId={}, voucherId={}", orderId, order.getVoucherId());

            java.util.Map<String, Object> refillPayload = new java.util.HashMap<>();
            refillPayload.put("voucherId", order.getVoucherId());
            refillPayload.put("refilledStock", 1);
            refillPayload.put("timestamp", System.currentTimeMillis());
            refillPayload.put("businessId", "refund-refill:" + orderId);
            outboxEventPublisher.publish(
                    KafkaTopics.VOUCHER_STOCK_REFILL,
                    "refund-refill:" + orderId,
                    "refund-refill:" + orderId,
                    "VOUCHER_STOCK_REFILL",
                    refillPayload);

            KafkaConsumerCommitHelper.commit(consumer, record);
        } catch (KafkaMessageExceptions.BizException e) {
            kafkaRetryRouter.routeAudit(message, message.getPayload(), e.getMessage());
            KafkaConsumerCommitHelper.commit(consumer, record);
            throw e;
        } catch (Exception e) {
            kafkaRetryRouter.routeRetry(message, message.getPayload());
            throw new KafkaMessageExceptions.RetryableException("Auto refund processing failed", e);
        }
    }

    private void handleVoucherOrder(VoucherOrder voucherOrder) {
        Long userId = voucherOrder.getUserId();
        RLock lock = redissonClient.getLock("lock:order:" + userId);
        try {
            boolean isLock = lock.tryLock(2, 10, TimeUnit.SECONDS);
            if (!isLock) {
                log.warn("秒杀订单加锁失败, userId={}, voucherId={}, orderId={}",
                        voucherOrder.getUserId(), voucherOrder.getVoucherId(), voucherOrder.getId());
                throw new KafkaMessageExceptions.RetryableException("订单锁获取失败");
            }
            voucherOrderKafkaService.createVoucherOrder(voucherOrder);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new KafkaMessageExceptions.RetryableException("订单处理被中断", e);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void createVoucherOrder(VoucherOrder voucherOrder) {
        if (voucherOrder.getUserId() == null || voucherOrder.getVoucherId() == null || voucherOrder.getId() == null) {
            throw new KafkaMessageExceptions.BizException("订单消息缺少必要字段");
        }

        Integer dbStockBefore = queryDbStock(voucherOrder.getVoucherId());
        String redisStockBefore = stringRedisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherOrder.getVoucherId());
        log.info("准备创建秒杀订单, orderId={}, userId={}, voucherId={}, dbStockBefore={}, redisStockBefore={}",
                voucherOrder.getId(), voucherOrder.getUserId(), voucherOrder.getVoucherId(), dbStockBefore, redisStockBefore);

        boolean isSuccess = seckillVoucherService.update(
                new LambdaUpdateWrapper<SeckillVoucher>()
                        .eq(SeckillVoucher::getVoucherId, voucherOrder.getVoucherId())
                        .gt(SeckillVoucher::getStock, 0)
                        .setSql("stock=stock-1"));
        if (!isSuccess) {
            Integer dbStockAfter = queryDbStock(voucherOrder.getVoucherId());
            String redisStockAfter = stringRedisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherOrder.getVoucherId());
            log.warn("秒杀库存扣减失败, orderId={}, userId={}, voucherId={}, dbStockBefore={}, dbStockAfter={}, redisStockBefore={}, redisStockAfter={}",
                    voucherOrder.getId(), voucherOrder.getUserId(), voucherOrder.getVoucherId(),
                    dbStockBefore, dbStockAfter, redisStockBefore, redisStockAfter);
            throw new KafkaMessageExceptions.RetryableException("库存扣减失败");
        }

        try {
            boolean saved = this.save(voucherOrder);
            if (!saved) {
                Integer dbStockAfter = queryDbStock(voucherOrder.getVoucherId());
                String redisStockAfter = stringRedisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherOrder.getVoucherId());
                log.error("秒杀订单保存失败, orderId={}, userId={}, voucherId={}, dbStockAfter={}, redisStockAfter={}",
                        voucherOrder.getId(), voucherOrder.getUserId(), voucherOrder.getVoucherId(), dbStockAfter, redisStockAfter);
                throw new KafkaMessageExceptions.RetryableException("秒杀订单保存失败");
            }
        } catch (DuplicateKeyException e) {
            log.warn("Detected duplicate order by database unique index, orderId={}, userId={}, voucherId={}",
                    voucherOrder.getId(), voucherOrder.getUserId(), voucherOrder.getVoucherId());
            return;
        }

        Integer dbStockAfter = queryDbStock(voucherOrder.getVoucherId());
        String redisStockAfter = stringRedisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherOrder.getVoucherId());
        log.info("秒杀订单创建成功, orderId={}, userId={}, voucherId={}, dbStockAfter={}, redisStockAfter={}",
                voucherOrder.getId(), voucherOrder.getUserId(), voucherOrder.getVoucherId(), dbStockAfter, redisStockAfter);
    }

    private void rollbackSeckillReservation(Long voucherId, Long userId) {
        try {
            stringRedisTemplate.execute(
                    SECKILL_KAFKA_ROLLBACK_SCRIPT,
                    Collections.emptyList(),
                    voucherId.toString(),
                    userId.toString());
            log.warn("Seckill reservation rolled back, userId={}, voucherId={}", userId, voucherId);
        } catch (Exception e) {
            log.error("Failed to rollback seckill reservation, voucherId={}, userId={}", voucherId, userId, e);
        }
    }

    private Integer queryDbStock(Long voucherId) {
        SeckillVoucher voucher = seckillVoucherService.getById(voucherId);
        return voucher == null ? null : voucher.getStock();
    }

    private void logOrderDiagnostics(String message, String rawPayload, VoucherOrder voucherOrder, Exception e) {
        Long voucherId = voucherOrder == null ? null : voucherOrder.getVoucherId();
        Long userId = voucherOrder == null ? null : voucherOrder.getUserId();
        Long orderId = voucherOrder == null ? null : voucherOrder.getId();
        Long existingOrderCount = null;
        Integer dbStock = null;
        String redisStock = null;

        if (voucherId != null) {
            dbStock = queryDbStock(voucherId);
            redisStock = stringRedisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherId);
        }
        if (voucherId != null && userId != null) {
            existingOrderCount = lambdaQuery()
                    .eq(VoucherOrder::getUserId, userId)
                    .eq(VoucherOrder::getVoucherId, voucherId)
                    .count();
        }

        log.error("{}, orderId={}, userId={}, voucherId={}, existingOrderCount={}, dbStock={}, redisStock={}, payload={}",
                message, orderId, userId, voucherId, existingOrderCount, dbStock, redisStock, rawPayload, e);
    }
}
