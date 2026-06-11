package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.cache.CacheOptions;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.OrderStatus;
import com.hmdp.entity.PayStatus;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import com.hmdp.utils.kafka.KafkaTopics;
import com.hmdp.utils.kafka.OutboxEventPublisher;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.annotation.Resource;

import static com.hmdp.utils.RedisConstants.SECKILL_RESERVATION;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

@Service
@Slf4j
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {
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
    /**
     * 自己注入自己为了获取代理对象 @Lazy 延迟注入 避免形成循环依赖
     */
    @Resource
    @Lazy
    private IVoucherOrderService voucherOrderService;
    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;
    //    private static final BlockingQueue<VoucherOrder> orderTasks=new ArrayBlockingQueue<>(1024*1024);
    private final ExecutorService seckillOrderExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "voucher-order-stream-consumer");
        thread.setDaemon(true);
        return thread;
    });
    private volatile boolean running;

    @PostConstruct
    private void init() {
        String queueName = "stream.orders";
        ensureConsumerGroup(queueName, "g1");
        running = true;
        seckillOrderExecutor.submit(() -> {
            while (running && !Thread.currentThread().isInterrupted()) {
                try {
                    //从消息队列中获取订单信息
                    List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
                            Consumer.from("g1", "c1")
                            , StreamReadOptions.empty().count(1).block(Duration.ofSeconds(2))
                            , StreamOffset.create(queueName, ReadOffset.lastConsumed())
                    );
                    //判断消息时候获取成功
                    if (list == null || list.isEmpty()) {
                        //获取失败 没有消息 继续循环
                        continue;
                    }
                    //获取成功 解析消息
                    MapRecord<String, Object, Object> record = list.get(0);
                    Map<Object, Object> values = record.getValue();
                    VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(values, new VoucherOrder(), true);
                    //下单
                    handleVoucherOrder(voucherOrder);
                    //ack确认消息
                    stringRedisTemplate.opsForStream().acknowledge(queueName, "g1", record.getId());
                } catch (Exception e) {
                    if (!running || Thread.currentThread().isInterrupted()) {
                        log.info("Voucher order stream consumer is stopping");
                        Thread.currentThread().interrupt();
                        break;
                    }
                    log.warn("Voucher order stream consumer error, retrying...", e);
                    ensureConsumerGroup(queueName, "g1");
                    handlePendingList();
                }
            }
            log.info("Voucher order stream consumer stopped");
        });
    }

    private void ensureConsumerGroup(String streamKey, String group) {
        try {
            stringRedisTemplate.opsForStream().createGroup(streamKey, group);
        } catch (Exception e) {
            // group might exist already, or stream doesn't exist yet — try MKSTREAM
            try {
                stringRedisTemplate.execute((org.springframework.data.redis.core.RedisCallback<Object>) connection -> {
                    connection.execute("XGROUP", "CREATE".getBytes(),
                            streamKey.getBytes(), group.getBytes(),
                            "$".getBytes(), "MKSTREAM".getBytes());
                    return null;
                });
            } catch (Exception ignored) {
                // group already exists, truly safe to ignore
            }
        }
    }

    @PreDestroy
    private void destroy() {
        running = false;
        seckillOrderExecutor.shutdownNow();
        log.info("Voucher order stream consumer shutdown requested");
    }

    private void handlePendingList() {
        String queueName = "stream.orders";
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                //从消息队列中获取订单信息
                List<MapRecord<String, Object, Object>> list = stringRedisTemplate.opsForStream().read(
                        Consumer.from("g1", "c1")
                        , StreamReadOptions.empty().count(1)
                        , StreamOffset.create(queueName, ReadOffset.from("0"))
                );
                //判断消息时候获取成功
                if (list == null || list.isEmpty()) {
                    //获取失败 没有消息 继续循环
                    break;
                }
                //获取成功 解析消息
                MapRecord<String, Object, Object> record = list.get(0);
                Map<Object, Object> values = record.getValue();
                VoucherOrder voucherOrder = BeanUtil.fillBeanWithMap(values, new VoucherOrder(), true);
                //下单
                handleVoucherOrder(voucherOrder);
                //ack确认消息
                stringRedisTemplate.opsForStream().acknowledge(queueName, "g1", record.getId());
            } catch (Exception e) {
                if (!running || Thread.currentThread().isInterrupted()) {
                    Thread.currentThread().interrupt();
                    break;
                }
                log.warn("Pending list error, retrying...", e);
                ensureConsumerGroup(queueName, "g1");
                try {
                    Thread.sleep(20);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void handleVoucherOrder(VoucherOrder voucherOrder) {
        Long userId = voucherOrder.getUserId();
        //创建锁对象（兜底）
        RLock lock = redissonClient.getLock("lock:order:" + userId);
        //获取锁
        boolean isLock = lock.tryLock();
        //判断是否获取锁成功
        if (!isLock) {
            //获取失败,返回错误或者重试
            throw new RuntimeException("发送未知错误");
        }
        try {
            voucherOrderService.createVoucherOrder(voucherOrder);
        } finally {
            //释放锁
            lock.unlock();
        }

    }

    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    CacheOptions STOCK_CACHE_OPTIONS = CacheOptions.builder()
        .redisTtl(600, TimeUnit.SECONDS)     // 10 分钟（秒杀结束就过期）
        .enableAvalancheGuard(false)          // stock 不需要随机 TTL
        .build();

    /**
     * 秒杀优惠券(消息队列)
     *
     * @param voucherId 券id
     * @return {@link Result}
     */
    @Override
    public Result seckillVoucher(Long voucherId) {
        //获取用户
        UserDTO user = UserHolder.getUser();

        String reservationKey = "seckill:eligible:" + voucherId;

        Boolean member = stringRedisTemplate.opsForSet().isMember(reservationKey, user.getId());
        if(Boolean.FALSE.equals(member)) {
            return Result.fail("非合法用户，无法抢购");
        }

        //获取订单id
        Long orderId = redisIdWorker.nextId("order");

        log.info("UserId :{} ,orderId :{}", user.getId(), orderId);
        //执行lua脚本
        Long res = stringRedisTemplate.execute(
                SECKILL_SCRIPT
                , Collections.emptyList()
                , voucherId.toString()
                , user.getId().toString()
                , orderId.toString());
        //判断结果是否为0
        int r = res.intValue();
        if (r != 0) {
            //不为0 没有购买资格
            return Result.fail(r == 1 ? "库存不足" : "禁止重复下单");
        }
        return Result.ok(orderId);
    }
    /**
     * 秒杀优惠券(异步)
     *
     * @param voucherId 券id
     * @return {@link Result}
     */
    /*@Override
    public Result seckillVoucher(Long voucherId) {
        //获取用户
        UserDTO user = UserHolder.getUser();
        //执行lua脚本
        Long res = stringRedisTemplate.execute(
                SECKILL_SCRIPT
                , Collections.emptyList()
                , voucherId.toString()
                ,user.getId().toString());
        //判断结果是否为0
        int r=res.intValue();
        if (r!=0){
            //不为0 没有购买资格
            return Result.fail(r==1?"库存不足":"禁止重复下单");
        }
        //为0有购买资格
        Long orderId = redisIdWorker.nextId("order");
        //创建订单
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setVoucherId(voucherId);
        voucherOrder.setUserId(UserHolder.getUser().getId());
        voucherOrder.setId(orderId);
        //存入阻塞队列
        orderTasks.add(voucherOrder);
        //返回订单id
        return Result.ok(orderId);
    }*/

    /**
     * 秒杀优惠券
     *
     * @param voucherId 券id
     * @return {@link Result}
     */
    /*@Override
    public Result seckillVoucher(Long voucherId) {
        //查询优惠券
        SeckillVoucher voucher = seckillVoucherService.getById(voucherId);
        //判断秒杀是否开始
        if (voucher.getBeginTime().isAfter(LocalDateTime.now())) {
            //秒杀尚未开始
            return Result.fail("秒杀尚未开始");
        }
        if (voucher.getEndTime().isBefore(LocalDateTime.now())) {
            //秒杀已经结束
            return Result.fail("秒杀已经结束");
        }
        //判断库存是否充足
        if (voucher.getStock() < 1) {
            //库存不足
            return Result.fail("库存不足");
        }
        Long userId = UserHolder.getUser().getId();
        //仅限单体应用使用
//        synchronized (userId.toString().intern()) {
//            //实现获取代理对象 比较复杂 我采用了自己注入自己的方式
//            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
//            return voucherOrderService.getResult(voucherId);
//        }
        //创建锁对象
//        SimpleRedisLock simpleRedisLock = new SimpleRedisLock("order:" + userId, stringRedisTemplate);
        RLock lock = redissonClient.getLock("lock:order:" + userId);
        //获取锁
//        boolean isLock = simpleRedisLock.tryLock(1200L);
        boolean isLock = lock.tryLock();
        //判断是否获取锁成功
        if (!isLock){
            //获取失败,返回错误或者重试
            return Result.fail("一人一单哦！");
        }
        try {
            return voucherOrderService.getResult(voucherId);
        } finally {
            //释放锁
            lock.unlock();
        }
    }*/
    @Override
    @NotNull
    @Transactional(rollbackFor = Exception.class)
    public Result getResult(Long voucherId) {
        //是否下单
        Long userId = UserHolder.getUser().getId();
        Long count = lambdaQuery()
                .eq(VoucherOrder::getVoucherId, voucherId)
                .eq(VoucherOrder::getUserId, userId)
                .count();
        if (count > 0) {
            return Result.fail("禁止重复购买");
        }
        //扣减库存
        boolean isSuccess = seckillVoucherService.update(
                new LambdaUpdateWrapper<SeckillVoucher>()
                        .eq(SeckillVoucher::getVoucherId, voucherId)
                        .gt(SeckillVoucher::getStock, 0)
                        .setSql("stock=stock-1"));
        if (!isSuccess) {
            //库存不足
            return Result.fail("库存不足");
        }
        //创建订单
        VoucherOrder voucherOrder = new VoucherOrder();
        Long orderId = redisIdWorker.nextId("order");
        voucherOrder.setVoucherId(voucherId);
        voucherOrder.setUserId(UserHolder.getUser().getId());
        voucherOrder.setId(orderId);
        this.save(voucherOrder);
        //返回订单id
        return Result.ok(orderId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void createVoucherOrder(VoucherOrder voucherOrder) {
        //扣减库存
        boolean isSuccess = seckillVoucherService.update(
                new LambdaUpdateWrapper<SeckillVoucher>()
                        .eq(SeckillVoucher::getVoucherId, voucherOrder.getVoucherId())
                        .gt(SeckillVoucher::getStock, 0)
                        .setSql("stock=stock-1"));
        //创建订单
        this.save(voucherOrder);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Result cancelOrderForTest(Long orderId) {
        VoucherOrder order = getById(orderId);
        if (order == null) {
            return Result.fail("订单不存在");
        }
        if (order.getOrderStatus() == OrderStatus.CANCELED) {
            return Result.fail("订单已被取消，不可重复取消");
        }
        if (order.getOrderStatus() == OrderStatus.COMPLETED) {
            return Result.fail("已完成订单不可取消");
        }
        // 已支付 → 取消需要走退款流程
        if (order.getPayStatus() == PayStatus.PAID) {
            order.setOrderStatus(OrderStatus.CANCELED);
            order.setPayStatus(PayStatus.REFUNDING);
            boolean updated = updateById(order);
            if (!updated) {
                return Result.fail("订单状态已变更，取消失败（乐观锁冲突）");
            }
            log.info("Order canceled with refund pending, orderId={}", orderId);
            return Result.ok("订单已取消，退款处理中");
        }
        // 未支付 → 直接取消
        if (order.getPayStatus() != PayStatus.UNPAID && order.getPayStatus() != PayStatus.PAYING) {
            return Result.fail("当前支付状态不允许取消");
        }
        order.setOrderStatus(OrderStatus.CANCELED);
        order.setPayStatus(PayStatus.UNPAID);
        boolean updated = updateById(order);
        if (!updated) {
            return Result.fail("订单状态已变更，取消失败（乐观锁冲突）");
        }
        log.info("Order canceled, orderId={}", orderId);
        return Result.ok("订单已取消");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Result handlePaymentSuccessForTest(Long orderId) {
        VoucherOrder order = getById(orderId);
        if (order == null) {
            return Result.fail("订单不存在");
        }
        if (order.getPayStatus() == PayStatus.PAID) {
            return Result.fail("订单已支付，不可重复支付");
        }
        if (order.getPayStatus() == PayStatus.REFUNDING || order.getPayStatus() == PayStatus.FULLY_REFUNDED) {
            return Result.fail("订单退款中或已退款，不可支付");
        }
        if (order.getOrderStatus() == OrderStatus.CANCELED) {
            // 已取消但收到支付 → 触发自动退款
            Map<String, Object> payload = new HashMap<>();
            payload.put("orderId", order.getId());
            payload.put("userId", order.getUserId());
            payload.put("voucherId", order.getVoucherId());
            payload.put("payTime", LocalDateTime.now().toString());
            payload.put("reason", "ORDER_CANCELED_BUT_PAID");
            String businessId = "voucher-order-refund:" + order.getId();
            outboxEventPublisher.publish(
                    KafkaTopics.ORDER_AUTO_REFUND,
                    businessId, businessId, "ORDER_AUTO_REFUND", payload);
            log.info("Auto refund triggered: canceled order received payment, orderId={}", orderId);
            return Result.ok("已触发自动退款流程");
        }
        // 正常支付流程
        order.setOrderStatus(OrderStatus.PAID);
        order.setPayStatus(PayStatus.PAID);
        order.setPayTime(LocalDateTime.now());
        boolean updated = updateById(order);
        if (!updated) {
            return Result.fail("订单状态已变更，支付确认失败（乐观锁冲突）");
        }
        log.info("Order payment confirmed, orderId={}", orderId);
        return Result.ok("订单支付成功");
    }
}
