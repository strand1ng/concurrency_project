# 缓存策略业务场景设计

> 基于 hmdp 项目现有业务，为四大缓存策略及其变体设计适配场景。
> 每个场景标注：策略映射、数据特征、读写比、一致性要求、实现要点。
> 目标是逐一实现，加深对策略选择的理解。

---

## 一、Cache-Aside（旁路缓存）—— 读多写少

### 场景 1：商铺分类列表 `ShopType`

| 维度 | 描述 |
|------|------|
| **数据特征** | 10-20 条记录，全量返回，极少变更 |
| **读写比** | 10000:1（每次进首页都查，一年改不了几次） |
| **一致性** | 最终一致，5 分钟窗口期可接受 |
| **击穿风险** | 无（全量查询，不存在单个 key） |
| **穿透风险** | 低（分类配置一定存在） |

**当前状态：** `ShopTypeServiceImpl.getTypeList()` 已用 Redis 缓存。

**实现要点：**

```java
// 1. 全量缓存，key = "cache:type"（不是按 id）
// 2. 读：L1 → L2 → DB，hit 直接返回 List<ShopType>
// 3. 写：新增/修改/删除分类时，evict("cache:type")
// 4. 首次查询 DB 后，全量写入 L2 + L1
```

**CacheOptions 建议：**

```java
CacheOptions.builder()
    .redisTtl(30, TimeUnit.MINUTES)     // 30 分钟不过期
    .localTtl(5, TimeUnit.MINUTES)
    .enableBreakdownGuard(false)         // 全量 key，无需击穿防护
    .enableAvalancheGuard(false)
    .build();
```

### 场景 2：用户详情 `User` / `UserInfo`

| 维度 | 描述 |
|------|------|
| **数据特征** | 按 userId 查询，用户量 10w+ |
| **读写比** | 500:1（看别人主页频繁，改资料偶尔） |
| **一致性** | 最终一致，昵称/头像 30s 延迟可接受 |
| **击穿风险** | 有（大 V 用户被频繁访问） |
| **穿透风险** | 有（恶意请求不存在的 userId） |

**当前状态：** `UserController.queryUserById()` 直接查 DB，无缓存。

**实现要点：**

```java
// UserServiceImpl 新增方法
public UserDTO queryUserWithCache(Long userId) {
    return cacheService.get(CACHE_USER_KEY, userId, UserDTO.class,
        id -> {
            User user = getById(id);
            return user == null ? null : BeanUtil.copyProperties(user, UserDTO.class);
        },
        USER_CACHE_OPTIONS);
}
```

**CacheOptions 建议：**
```java
CacheOptions.builder()
    .redisTtl(10, TimeUnit.MINUTES)
    .localTtl(2, TimeUnit.MINUTES)
    .nullValueTtl(1, TimeUnit.MINUTES)   // 防穿透
    .enableBreakdownGuard(true)           // 防击穿（大 V）
    .ableAvalancheGuard(true)
    .build();
```

---

## 二、Cache-Aside + Double Delete —— 读写混合、写并发低

### 场景 3：商铺信息更新 `Shop.update`

| 维度 | 描述 |
|------|------|
| **数据特征** | 商家修改名称、地址、营业时间等 |
| **读写比** | 1000:1（浏览多，编辑极少） |
| **一致性** | 不能接受脏读——更新后用户必须看到新数据 |
| **并发写** | 几乎不存在（同一商家同时编辑的概率极低） |
| **脏读窗口** | Double Delete 覆盖：删缓存→写DB→sleep(200ms)→再删 |

**当前状态：** `ShopServiceImpl.update()` 手动调 `cacheService.evict()`。

**改为 Double Delete：**

```java
@Override
@Transactional
public Result update(Shop shop) {
    if (shop.getId() == null) return Result.fail("id不能为空");
    String key = CACHE_SHOP_KEY + shop.getId();
    
    // Double Delete：删缓存 → 更新DB → 延迟 → 再删
    cacheFacade.doubleDelete(key, () -> updateById(shop), 200);
    return Result.ok();
}
```

**Double Delete 流程：**
```
1. evict(key)         ← 第一次删，防止读请求拿到旧缓存
2. updateById(shop)   ← 更新 DB
3. Thread.sleep(200)  ← 等待并发读请求完成（读请求 RT × 2）
4. evict(key)         ← 第二次删，清理第 2-3 步之间写入的脏数据
```

**CacheOptions 建议：** 同 Shop 读（Cache-Aside），启用击穿防护。

---

## 三、Read-Through + 逻辑过期 —— 热点数据永远不阻塞用户

### 场景 4：秒杀商品详情 `SeckillVoucher`

| 维度 | 描述 |
|------|------|
| **数据特征** | 秒杀时段内，单一商品被数万人同时刷新 |
| **读写比** | 100000:1（秒杀时段） |
| **一致性** | 商品信息（标题、价格）不变更，只有 stock 实时变化 |
| **击穿风险** | 极高——秒杀开始时缓存集体过期就是灾难 |
| **逻辑过期优势** | 缓存永不删除，过期了也返回旧数据 + 异步重建 |

**当前状态：** `VoucherServiceImpl.queryVoucherOfShop()` 用 Redis cache-aside，无逻辑过期。

**实现要点：**

```java
// VoucherServiceImpl 改造
public List<Voucher> queryVoucherOfShopWithCache(Long shopId) {
    // 全量 list 的 key
    String key = "cache:voucher:shop:" + shopId;
    
    // 使用 Read-Through + 逻辑过期
    // CacheFacade 内部：L1 miss → 读 L2 逻辑过期格式 → 
    //   未过期 → 返回
    //   已过期 → 返回旧值 + 异步重建
    //   miss   → 加锁查 DB → 写逻辑过期格式
    return readThroughCache.getWithLogicalExpire(
        "cache:voucher:shop:", shopId, List.class,
        id -> getBaseMapper().queryVoucherOfShop(id),
        LOGICAL_EXPIRE_OPTIONS);
}
```

**CacheOptions 建议：**
```java
CacheOptions.builder()
    .redisTtl(30, TimeUnit.MINUTES)       // 物理 TTL（逻辑过期时间的 2 倍）
    .enableLogicalExpire(true)             // 开启逻辑过期
    .logicalExpireSeconds(600L)            // 10 分钟逻辑过期
    .enableBreakdownGuard(true)
    .build();
```

**逻辑过期数据流：**
```
请求秒杀商品详情
  → L1 miss
  → L2 命中 {data:..., expireTime: 10:30:00}
  → 当前时间 10:31:00 → 已过期
  → 返回旧数据（用户看到秒杀页面，不阻塞！）
  → 异步线程 getLock → double check → 查 DB → 写新 RedisData → unlock
  → 下次请求拿到新数据
```

### 场景 5：热门笔记详情 `Blog`

| 维度 | 描述 |
|------|------|
| **当前状态** | ✅ 已实现（`BLOG_CACHE_OPTIONS.enableLogicalExpire(true)`） |

---

## 四、Write-Through + CAS —— 强一致性，版本号防脏写

### 场景 6：秒杀库存扣减 `SeckillVoucher.stock`

| 维度 | 描述 |
|------|------|
| **数据特征** | 秒杀期间 stock 频繁 -1，读和写都是高并发 |
| **读写比** | 10:1（读多但写也非常频繁） |
| **一致性** | **强一致性必须**——库存超卖 = 资损 |
| **并发脏写** | 极高——数千人同时下单，多线程同时更新 stock |
| **CAS 必要性** | 写缓存时必须验证版本号，旧版本不能覆盖新版本 |

**当前状态：** 秒杀用 Redis Lua 脚本原子扣减 + Redis Stream 异步写 DB，已经绕过了缓存层。Write-Through 可以替代当前的 `SeckillVoucherServiceImpl` 部分逻辑。

**实现要点：**

```java
// 秒杀下单中的库存扣减
public boolean deductStockWithWriteThrough(Long voucherId) {
    // 1. 从 Redis 读当前 stock（L2）
    String key = "seckill:stock:" + voucherId;
    
    // 2. 用 Write-Through + CAS 写回
    //    Lua 脚本：检查 version，扣减 stock，写回
    //    版本号 = seckillVoucher.getUpdateTime() 的 epoch millis
    SeckillVoucher voucher = seckillVoucherService.getById(voucherId);
    long version = voucher.getUpdateTime()
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    
    boolean written = cacheFacade.putWithCAS(
        "seckill:stock:", voucherId, 
        voucher.getStock() - 1,   // 新值
        version,                   // 版本号
        () -> {                    // DB 同步写
            seckillVoucherService.update(
                new LambdaUpdateWrapper<SeckillVoucher>()
                    .eq(SeckillVoucher::getVoucherId, voucherId)
                    .gt(SeckillVoucher::getStock, 0)
                    .setSql("stock = stock - 1"));
        },
        STOCK_CACHE_OPTIONS);
    
    return written; // false = 版本冲突，重试或失败
}
```

**CAS Lua 脚本（Redis 原子执行）：**
```lua
-- 当前版本 >= 新版本 → 拒绝（已有更新的写入）
-- 当前版本 < 新版本  → 写入
local currentVersion = tonumber(redis.call('GET', KEYS[1] .. ':version') or '0')
local newVersion = tonumber(ARGV[2])
if newVersion < currentVersion then return 0 end
redis.call('SET', KEYS[1], ARGV[1])
redis.call('SET', KEYS[1] .. ':version', newVersion)
return 1
```

**CacheOptions 建议：**
```java
CacheOptions.builder()
    .redisTtl(600, TimeUnit.SECONDS)     // 10 分钟（秒杀结束就过期）
    .enableAvalancheGuard(false)          // stock 不需要随机 TTL
    .build();
```

### 场景 7：订单状态流转 `VoucherOrder.status`

| 维度 | 描述 |
|------|------|
| **数据特征** | 状态机 1→2→3→4→5→6，单向流转，不可逆 |
| **一致性** | 强一致——支付成功和取消同时发生，只能有一个生效 |
| **CAS 版本号** | version = order.getUpdateTime()，防止并发修改 |

**实现要点：**
```java
public boolean transitionStatus(Long orderId, int fromStatus, int toStatus) {
    // 版本号 = updateTime，保证只有最新写入生效
    VoucherOrder order = getById(orderId);
    if (order.getStatus() != fromStatus) return false;
    
    long version = order.getUpdateTime()
        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    
    return cacheFacade.putWithCAS(
        "cache:order:", orderId,
        buildOrderCache(order, toStatus),   // 带新状态的缓存对象
        version,
        () -> update(new LambdaUpdateWrapper<VoucherOrder>()
            .eq(VoucherOrder::getId, orderId)
            .eq(VoucherOrder::getStatus, fromStatus)
            .set(VoucherOrder::getStatus, toStatus)
            .set(VoucherOrder::getPayTime, LocalDateTime.now())),
        ORDER_CACHE_OPTIONS);
}
```

---

## 五、Write-Behind —— 高并发写，异步刷盘

### 场景 8：笔记点赞数 `Blog.liked`

| 维度 | 描述 |
|------|------|
| **数据特征** | 点赞/取消点赞频繁，liked 字段实时 +1/-1 |
| **读写比** | 100:1（阅赞比 100 是正常水平） |
| **一致性** | 最终一致——liked 数 5s 延迟可接受 |
| **批量化收益** | 100 个点赞合并成 1 条 SQL：`UPDATE SET liked = liked + 100` |

**当前状态：** `BlogServiceImpl.likeBlog()` 同步更新 MySQL liked 字段 + Redis ZSet。

**改为 Write-Behind：**

```java
// BlogServiceImpl.likeBlog 改造
public Result likeBlog(Long blogId) {
    String key = "cache:blog:liked:" + blogId;
    Long userId = UserHolder.getUser().getId();
    
    // 1. Redis ZSet toggle（保持现有逻辑）
    Boolean alreadyLiked = stringRedisTemplate.opsForZSet()
        .score("blog:liked:" + blogId, userId.toString()) != null;
    if (alreadyLiked) {
        stringRedisTemplate.opsForZSet().remove("blog:liked:" + blogId, userId.toString());
    } else {
        stringRedisTemplate.opsForZSet().add("blog:liked:" + blogId, userId.toString(), System.currentTimeMillis());
    }
    
    // 2. Write-Behind：更新 Redis liked 计数 → 异步批量刷 DB
    //    不再同步 update blog set liked = liked + 1
    int delta = alreadyLiked ? -1 : 1;
    cacheFacade.writeBehind(
        "cache:blog:liked:", blogId,
        delta,
        d -> {   // Consumer<Object> dbUpdater，被 @Scheduled flush 时调用
            lambdaUpdate()
                .eq(Blog::getId, blogId)
                .setSql("liked = liked + " + d)
                .update();
        },
        WRITE_BEHIND_OPTIONS);
    
    return Result.ok();
}
```

**Write-Behind 数据流：**
```
用户点赞
  → Redis ZSet toggle（实时，微秒级）
  → WriteBuffer.merge(blogId, delta)     ← 内存聚合
  → 返回 "点赞成功"
                                    ↓
  @Scheduled(fixedDelay=5000)      ← 每 5 秒
  → flush()
  → 同 key 的多次写入合并成一个 delta
  → UPDATE blog SET liked = liked + mergedDelta WHERE id = ?
  → 一条 SQL 更新 100 个点赞！
```

**CacheOptions 建议：**
```java
CacheOptions.builder()
    .redisTtl(600, TimeUnit.SECONDS)
    .build();
```

### 场景 9：笔记评论数 `Blog.comments`

| 维度 | 描述 |
|------|------|
| **当前状态** | 同步更新，逻辑同 liked |
| **差异** | 评论不会有"取消"操作（不能撤回），只有 +1 |

### 场景 10：商铺热度分 `Shop.score`

| 维度 | 描述 |
|------|------|
| **数据特征** | 每次用户评分后需重新计算 1-5 分的加权平均 |
| **计算延迟** | 允许 5s 延迟（最终一致） |
| **批量化** | 合并多次评分，一次 SQL 刷新 |

---

## 六、策略选择速查

```
你的业务是...                            用哪个策略？
─────────────────────────────────────────────────────────
读多写少（1000:1）+ 数据不常变            Cache-Aside
读多写少 + 偶尔写 + 不想有脏读            Cache-Aside + Double Delete
热点数据 + 不想用户等待缓存重建           Read-Through + 逻辑过期
写频繁 + 库存/金额等不可错                Write-Through + CAS
写频繁 + 计数/评分等可延迟                Write-Behind
多台服务器 + 本地缓存                     + Canal 自动淘汰 + Pub/Sub 广播
```

---

## 七、实现顺序建议

| 序号 | 场景 | 策略 | 难度 | 文件 |
|------|------|------|------|------|
| 1 | ShopType 列表 | Cache-Aside | ⭐ | `ShopTypeServiceImpl` 改造 |
| 2 | User 详情 | Cache-Aside | ⭐⭐ | `UserServiceImpl` 新增方法 |
| 3 | Shop 更新 | Double Delete | ⭐ | `ShopServiceImpl.update` 改造 |
| 4 | SeckillVoucher 详情 | Read-Through + 逻辑过期 | ⭐⭐⭐ | `VoucherServiceImpl` 改造 |
| 5 | Blog 点赞计数 | Write-Behind | ⭐⭐ | `BlogServiceImpl.likeBlog` 改造 |
| 6 | 订单状态流转 | Write-Through + CAS | ⭐⭐⭐ | `VoucherOrderServiceImpl` 新增 |
| 7 | 秒杀库存扣减 | Write-Through + CAS | ⭐⭐⭐⭐ | `VoucherOrderServiceImpl` 新增 |
