package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.cache.sync.HotUserBitmapCache;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Follow;
import com.hmdp.mapper.FollowMapper;
import com.hmdp.service.IFollowService;
import com.hmdp.service.IUserService;
import com.hmdp.utils.FollowBitmapUtils;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.roaringbitmap.RoaringBitmap;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static com.hmdp.utils.RedisConstants.*;

@Service
@Slf4j
public class FollowServiceImpl extends ServiceImpl<FollowMapper, Follow> implements IFollowService {
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private IUserService userService;
    @Resource
    private HotUserBitmapCache hotUserBitmapCache;

    private static final ObjectMapper objectMapper = new ObjectMapper();

    private static final String BITMAP_INVALIDATE_CHANNEL = "follow:bitmap:invalidate";

    // ═══════════════════════ follow / unfollow ═══════════════════════

    @Override
    public Result follow(Long followUserId, Boolean isFollow) {
        Long userId = UserHolder.getUser().getId();

        if (isFollow) {
            Follow follow = new Follow();
            follow.setFollowUserId(followUserId);
            follow.setUserId(userId);
            boolean isSuccess = save(follow);
            if (isSuccess) {
                stringRedisTemplate.opsForSet().add(FOLLOW_SET_KEY + userId, followUserId.toString());
                addToBitmap(userId, followUserId);
                stringRedisTemplate.opsForValue().increment(FOLLOWERS_COUNT_KEY + followUserId);
                onFollowChanged(userId);   // 当前用户的 Bitmap 变了
                invalidateMutualCache(userId, followUserId);
            }
        } else {
            boolean isSuccess = remove(new LambdaQueryWrapper<Follow>()
                    .eq(Follow::getUserId, userId)
                    .eq(Follow::getFollowUserId, followUserId));
            if (isSuccess) {
                stringRedisTemplate.opsForSet().remove(FOLLOW_SET_KEY + userId, followUserId.toString());
                removeFromBitmap(userId, followUserId);
                stringRedisTemplate.opsForValue().decrement(FOLLOWERS_COUNT_KEY + followUserId);
                onFollowChanged(userId);   // 当前用户的 Bitmap 变了
                invalidateMutualCache(userId, followUserId);
            }
        }
        return Result.ok();
    }

    /**
     * 用户的关注关系发生变化后：
     *   1. 刷新本地 Caffeine Bitmap 缓存（Layer 3）
     *   2. 广播 Pub/Sub 通知其他节点失效该用户的本地 Bitmap
     */
    private void onFollowChanged(Long userId) {
        if (isHotUser(userId)) {
            hotUserBitmapCache.invalidate(userId);
            try {
                stringRedisTemplate.convertAndSend(BITMAP_INVALIDATE_CHANNEL, userId.toString());
            } catch (Exception e) {
                log.warn("Failed to publish bitmap invalidation for userId={}", userId, e);
            }
        }
    }

    @Override
    public Result isFollow(Long followUserId) {
        Long userId = UserHolder.getUser().getId();
        Long count = lambdaQuery()
                .eq(Follow::getUserId, userId)
                .eq(Follow::getFollowUserId, followUserId)
                .count();
        return Result.ok(count > 0);
    }

    // ═══════════════════════ 原有共同关注（保持兼容） ═══════════════════════

    @Override
    public Result followCommons(Long id) {
        Long userId = UserHolder.getUser().getId();
        Set<String> intersect = stringRedisTemplate.opsForSet()
                .intersect(FOLLOW_SET_KEY + userId, FOLLOW_SET_KEY + id);
        if (intersect == null || intersect.isEmpty()) {
            return Result.ok(Collections.emptyList());
        }
        List<Long> ids = intersect.stream().map(Long::valueOf).collect(Collectors.toList());
        List<UserDTO> collect = userService.listByIds(ids).stream()
                .map(user -> BeanUtil.copyProperties(user, UserDTO.class))
                .collect(Collectors.toList());
        return Result.ok(collect);
    }

    // ═══════════════════════ Layer 1: 共同关注数量（实时计算 + 异常降级） ═══════════════════════

    @Override
    public Result mutualFollowCount(Long targetUserId) {
        Long currentUserId = UserHolder.getUser().getId();
        String staleKey = buildCountCacheKey(currentUserId, targetUserId);

        try {
            int count = computeMutualCount(currentUserId, targetUserId);
            // 旁路缓存：写入 30s TTL 的旧值，用于 Redis 异常时的降级
            stringRedisTemplate.opsForValue().set(staleKey, String.valueOf(count), MUTUAL_COUNT_STALE_TTL, TimeUnit.SECONDS);
            return Result.ok(count);
        } catch (Exception e) {
            log.warn("Failed to compute mutual count, trying stale cache. userId={}, target={}",
                    currentUserId, targetUserId, e);
            String stale = stringRedisTemplate.opsForValue().get(staleKey);
            if (stale != null) {
                return Result.ok(Integer.parseInt(stale));
            }
            // 无旧值可用，优雅降级返回 0
            return Result.ok(0);
        }
    }

    // ═══════════════════════ Layer 2 + 3: 共同关注列表（按需缓存 + 热点加速） ═══════════════════════

    @Override
    public Result mutualFollowList(Long targetUserId, Integer page, Integer pageSize) {
        Long currentUserId = UserHolder.getUser().getId();
        if (page == null || page < 1) page = 1;
        if (pageSize == null || pageSize < 1) pageSize = 20;

        String cacheKey = buildMutualCacheKey(currentUserId, targetUserId);
        boolean isHot = isHotUser(Math.max(currentUserId, targetUserId));

        // 查缓存
        String cached = stringRedisTemplate.opsForValue().get(cacheKey);
        if (cached != null) {
            if ("[]".equals(cached)) {
                return Result.ok(Collections.emptyList());
            }
            List<UserDTO> allCached = deserializeUserList(cached);
            if (allCached != null) {
                return Result.ok(paginate(allCached, page, pageSize));
            }
        }

        // 计算共同关注
        long[] mutualIds = computeMutualIds(currentUserId, targetUserId);

        if (mutualIds.length == 0) {
            cacheEmpty(cacheKey);
            return Result.ok(Collections.emptyList());
        }

        List<Long> idList = LongStream.of(mutualIds).boxed().collect(Collectors.toList());
        List<UserDTO> userDTOs = userService.listByIds(idList).stream()
                .map(user -> BeanUtil.copyProperties(user, UserDTO.class))
                .collect(Collectors.toList());

        // 写入 Redis 缓存（只缓存前 MUTUAL_LIST_MAX 个）
        List<UserDTO> toCache = userDTOs.size() > MUTUAL_LIST_MAX
                ? userDTOs.subList(0, MUTUAL_LIST_MAX) : userDTOs;
        long ttl = isHot ? MUTUAL_HOT_LIST_TTL : MUTUAL_LIST_TTL;
        stringRedisTemplate.opsForValue().set(cacheKey, serializeUserList(toCache), ttl, TimeUnit.MINUTES);

        return Result.ok(paginate(userDTOs, page, pageSize));
    }

    // ═══════════════════════ Bitmap 存储（Redis + Caffeine 本地） ═══════════════════════

    private void addToBitmap(Long userId, Long followUserId) {
        String key = FOLLOW_BITMAP_KEY + userId;
        byte[] existing = getRawFromRedis(key);
        byte[] updated = FollowBitmapUtils.addUser(existing, followUserId);
        setRawToRedis(key, updated);
    }

    private void removeFromBitmap(Long userId, Long followUserId) {
        String key = FOLLOW_BITMAP_KEY + userId;
        byte[] existing = getRawFromRedis(key);
        if (existing == null || existing.length == 0) return;
        byte[] updated = FollowBitmapUtils.removeUser(existing, followUserId);
        setRawToRedis(key, updated);
    }

    // ═══════════════════════ 核心计算 ═══════════════════════

    private int computeMutualCount(Long userId1, Long userId2) {
        byte[] b1 = getBitmap(userId1);
        byte[] b2 = getBitmap(userId2);
        if (isEmpty(b1) || isEmpty(b2)) return 0;
        return FollowBitmapUtils.mutualCount(b1, b2);
    }

    private long[] computeMutualIds(Long userId1, Long userId2) {
        byte[] b1 = getBitmap(userId1);
        byte[] b2 = getBitmap(userId2);
        if (isEmpty(b1) || isEmpty(b2)) return new long[0];
        return FollowBitmapUtils.mutualUserIds(b1, b2);
    }

    /**
     * 获取用户关注位图，按优先级：Caffeine → Redis → DB 回源。
     * Layer 3 热点加速：热点用户的 Bitmap 优先从本地 Caffeine 取。
     */
    private byte[] getBitmap(Long userId) {
        // 1. Caffeine 本地缓存（热点用户加速，Layer 3）
        byte[] cached = hotUserBitmapCache.getIfCached(userId);
        if (cached != null) return cached;

        // 2. Redis + DB 回源
        byte[] fromRedis = getBitmapFromRedis(userId);

        // 3. 是热点用户 → 写入 Caffeine 供后续查询复用
        if (fromRedis != null && isHotUser(userId)) {
            hotUserBitmapCache.put(userId, fromRedis);
        }
        return fromRedis;
    }

    /**
     * Redis → DB 回源的完整链路。
     * 使用 EXISTS + SETNX 防止缓存穿透和并发重建。
     */
    private byte[] getBitmapFromRedis(Long userId) {
        String key = FOLLOW_BITMAP_KEY + userId;
        return stringRedisTemplate.execute(
                (org.springframework.data.redis.core.RedisCallback<byte[]>) connection -> {
                    byte[] keyBytes = key.getBytes();
                    // 已存在（含空数组，表示"用户无关注"）→ 直接返回
                    if (connection.exists(keyBytes)) {
                        return connection.get(keyBytes);
                    }
                    // 回源 DB
                    List<Follow> follows = getBaseMapper().selectList(
                            new LambdaQueryWrapper<Follow>().eq(Follow::getUserId, userId));
                    RoaringBitmap bitmap = new RoaringBitmap();
                    for (Follow f : follows) {
                        bitmap.add(f.getFollowUserId().intValue());
                    }
                    byte[] serialized = FollowBitmapUtils.serialize(bitmap);
                    byte[] finalData = serialized.length == 0 ? new byte[0] : serialized;
                    // SETNX 防并发重建
                    connection.setNX(keyBytes, finalData);
                    connection.expire(keyBytes, TimeUnit.DAYS.toSeconds(7));
                    if (finalData.length == 0) return finalData;
                    byte[] winner = connection.get(keyBytes);
                    return winner != null && winner.length > 0 ? winner : finalData;
                }, true);
    }

    // ═══════════════════════ Redis 原始字节读写 ═══════════════════════

    private byte[] getRawFromRedis(String key) {
        return stringRedisTemplate.execute(
                (org.springframework.data.redis.core.RedisCallback<byte[]>) connection ->
                        connection.get(key.getBytes()), true);
    }

    private void setRawToRedis(String key, byte[] data) {
        stringRedisTemplate.execute(
                (org.springframework.data.redis.core.RedisCallback<Void>) connection -> {
                    connection.set(key.getBytes(), data);
                    return null;
                }, true);
    }

    // ═══════════════════════ 缓存管理 ═══════════════════════

    private String buildMutualCacheKey(Long uid1, Long uid2) {
        long smaller = Math.min(uid1, uid2);
        long larger = Math.max(uid1, uid2);
        return MUTUAL_LIST_CACHE_KEY + smaller + ":" + larger;
    }

    private String buildCountCacheKey(Long uid1, Long uid2) {
        long smaller = Math.min(uid1, uid2);
        long larger = Math.max(uid1, uid2);
        return MUTUAL_COUNT_CACHE_KEY + smaller + ":" + larger;
    }

    private boolean isHotUser(Long userId) {
        String key = FOLLOWERS_COUNT_KEY + userId;
        String val = stringRedisTemplate.opsForValue().get(key);
        if (val == null) {
            long count = lambdaQuery().eq(Follow::getFollowUserId, userId).count();
            stringRedisTemplate.opsForValue().set(key, String.valueOf(count));
            return count >= HOT_USER_FOLLOWER_THRESHOLD;
        }
        return Long.parseLong(val) >= HOT_USER_FOLLOWER_THRESHOLD;
    }

    /**
     * 分级失效（只有关注列表变化一方的共同关注缓存会变脏）：
     *   1. 精确删除当前两人的缓存（O(1)，必须）
     *   2. 若变化的用户是热点用户 → 全量失效含该用户的所有缓存
     *   3. 普通用户 → 靠 TTL 自然过期（10 分钟）
     *
     * 注意：followUserId 的关注列表并未变化，不需要扫描。
     */
    private void invalidateMutualCache(Long userId, Long followUserId) {
        stringRedisTemplate.delete(buildMutualCacheKey(userId, followUserId));
        stringRedisTemplate.delete(buildCountCacheKey(userId, followUserId));
        if (isHotUser(userId)) {
            scanAndDeleteMutualCaches(userId);
        }
    }

    private void scanAndDeleteMutualCaches(Long hotUserId) {
        try {
            Set<String> keys1 = stringRedisTemplate.keys(MUTUAL_LIST_CACHE_KEY + hotUserId + ":*");
            Set<String> keys2 = stringRedisTemplate.keys(MUTUAL_LIST_CACHE_KEY + "*:" + hotUserId);
            if (keys1 != null && !keys1.isEmpty()) stringRedisTemplate.delete(keys1);
            if (keys2 != null && !keys2.isEmpty()) stringRedisTemplate.delete(keys2);
            // 同时失效 count 缓存
            Set<String> keys3 = stringRedisTemplate.keys(MUTUAL_COUNT_CACHE_KEY + hotUserId + ":*");
            Set<String> keys4 = stringRedisTemplate.keys(MUTUAL_COUNT_CACHE_KEY + "*:" + hotUserId);
            if (keys3 != null && !keys3.isEmpty()) stringRedisTemplate.delete(keys3);
            if (keys4 != null && !keys4.isEmpty()) stringRedisTemplate.delete(keys4);
        } catch (Exception e) {
            log.warn("Failed to invalidate mutual caches for hotUserId={}", hotUserId, e);
        }
    }

    private void cacheEmpty(String cacheKey) {
        stringRedisTemplate.opsForValue().set(cacheKey, "[]", MUTUAL_LIST_NULL_TTL, TimeUnit.MINUTES);
    }

    private boolean isEmpty(byte[] data) {
        return data == null || data.length == 0;
    }

    // ═══════════════════════ 序列化辅助 ═══════════════════════

    private String serializeUserList(List<UserDTO> users) {
        try {
            return objectMapper.writeValueAsString(users);
        } catch (Exception e) {
            log.error("Failed to serialize user list", e);
            return "[]";
        }
    }

    private List<UserDTO> deserializeUserList(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<List<UserDTO>>() {});
        } catch (Exception e) {
            log.error("Failed to deserialize user list", e);
            return null;
        }
    }

    private List<UserDTO> paginate(List<UserDTO> all, int page, int pageSize) {
        int from = (page - 1) * pageSize;
        if (from >= all.size()) return Collections.emptyList();
        int to = Math.min(from + pageSize, all.size());
        return all.subList(from, to);
    }
}
