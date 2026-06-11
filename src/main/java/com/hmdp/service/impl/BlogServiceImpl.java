package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.extra.ssh.JschUtil;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.dto.ScrollResult;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Blog;
import com.hmdp.entity.Follow;
import com.hmdp.entity.User;
import com.hmdp.mapper.BlogMapper;
import com.hmdp.service.IBlogService;
import com.hmdp.service.IFollowService;
import com.hmdp.service.IUserService;
import com.hmdp.cache.CacheFacade;
import com.hmdp.cache.CacheOptions;
import com.hmdp.cache.CacheService;
import com.hmdp.utils.kafka.KafkaTopics;
import com.hmdp.utils.kafka.OutboxEventPublisher;
import com.hmdp.utils.kafka.ReliableKafkaMessage;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.SystemConstants;
import com.hmdp.utils.UserHolder;

import org.apache.kafka.common.protocol.types.Field.Str;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.web.context.annotation.RequestScope;

import javax.annotation.Resource;

import static com.hmdp.utils.RedisConstants.BLOG_LIKED_KEY;
import static com.hmdp.utils.RedisConstants.CACHE_BLOG_KEY;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collector;
import java.util.stream.Collectors;

@Service
@Slf4j
public class BlogServiceImpl extends ServiceImpl<BlogMapper, Blog> implements IBlogService {
    @Resource
    private IUserService userService;
    @Resource
    private IFollowService followService;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private CacheService cacheService;
    @Resource
    private OutboxEventPublisher outboxEventPublisher;
    @Resource
    private CacheFacade cacheFacade;

    private static final CacheOptions BLOG_CACHE_OPTIONS = CacheOptions.builder()
            .redisTtl(30, java.util.concurrent.TimeUnit.MINUTES)
            .localTtl(5, java.util.concurrent.TimeUnit.MINUTES)
            .nullValueTtl(2, java.util.concurrent.TimeUnit.MINUTES)
            .enablePenetrationGuard(true)
            .enableBreakdownGuard(true)
            .enableAvalancheGuard(true)
            .enableLogicalExpire(true)
            .logicalExpireSeconds(600L)
            .build();

    private static final String BATCH_SET_WITH_TTL_LUA =
        "local keyCount = #KEYS " +
        "for i = 1, keyCount do " +
        "   local key = KEYS[i] " +
        "   local value = ARGV[i] " +
        "   local ttl = ARGV[i + keyCount] " +
        "   redis.call('SET', key, value) " +
        "   redis.call('EXPIRE', key, ttl) " +
        "end " +
        "return 1";

    // 预加载脚本，提升执行性能
    private static final DefaultRedisScript<Long> BATCH_SET_SCRIPT;
    static {
        BATCH_SET_SCRIPT = new DefaultRedisScript<>();
        BATCH_SET_SCRIPT.setScriptText(BATCH_SET_WITH_TTL_LUA);
        BATCH_SET_SCRIPT.setResultType(Long.class);
    }

    @Override
    public Result queryHotBlog(Integer current) {
        // 根据用户查询
        Page<Blog> page = query()
                .orderByDesc("liked")
                .page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));
        // 获取当前页数据
        List<Blog> records = page.getRecords();
        // 查询用户
        records.forEach(blog -> {
            queryBlogUser(blog);
            isBlogLiked(blog);
        });
        return Result.ok(records);
    }

    @Override
    public Result queryBlogById(Long id) {
        Blog blog = cacheService.get(
                CACHE_BLOG_KEY, id, Blog.class,
                this::getById,
                BLOG_CACHE_OPTIONS);
        if (blog == null) {
            return Result.fail("博客不存在");
        }
        queryBlogUser(blog);
        isBlogLiked(blog);
        return Result.ok(blog);
    }

    CacheOptions WRITE_BEHIND_OPTIONS  = CacheOptions.builder()
        .redisTtl(600, TimeUnit.SECONDS)
        .build();

    @Override
    public Result likeBlog(Long blogId) {
        // 获取当前登陆用户
        Long userId = UserHolder.getUser().getId();
        // 判断当前用户时候点赞
        String key = RedisConstants.BLOG_LIKED_KEY + blogId;
        // 1. Redis ZSet toggle（保持现有逻辑）
        Boolean alreadyLiked = stringRedisTemplate.opsForZSet()
            .score(BLOG_LIKED_KEY + blogId, userId.toString()) != null;
        if (alreadyLiked) {
            stringRedisTemplate.opsForZSet().remove(RedisConstants.BLOG_LIKED_KEY + blogId, userId.toString());
        } else {
            stringRedisTemplate.opsForZSet().add(RedisConstants.BLOG_LIKED_KEY + blogId, userId.toString(), System.currentTimeMillis());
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
            WRITE_BEHIND_OPTIONS
        );
        
        return Result.ok();
    }

    @Override
    public Result queryBlogLikesById(Long id) {
        String key = RedisConstants.BLOG_LIKED_KEY + id;
        // 查询top5的点赞用户
        Set<String> top5 = stringRedisTemplate.opsForZSet().range(key, 0, 6);
        if (top5 == null || top5.isEmpty()) {
            return Result.ok(Collections.emptyList());
        }
        // 解析出用户id
        List<Long> userIds = top5.stream().map(Long::valueOf).collect(Collectors.toList());
        String join = StrUtil.join(",", userIds);
        // 根据id查询用户
        // List<UserDTO> userDTOS = userService.lambdaQuery()
        // .in(User::getId,userIds)
        // .last("order by field(id,"+join+")")
        // .list()
        // .stream().map(user ->
        // BeanUtil.copyProperties(user, UserDTO.class)
        // ).collect(Collectors.toList());

        // 修复，数据库只负责查，排序在 Java 做：
        List<User> users = userService.lambdaQuery()
                .in(User::getId, userIds)
                .list();

        // 建立 id -> 顺序 映射
        Map<Long, Integer> orderMap = new HashMap<>();
        for (int i = 0; i < userIds.size(); i++) {
            orderMap.put(userIds.get(i), i);
        }

        // 按 Redis 顺序排序
        List<UserDTO> userDTOS = users.stream()
                .sorted(Comparator.comparingInt(u -> orderMap.get(u.getId())))
                .map(user -> BeanUtil.copyProperties(user, UserDTO.class))
                .collect(Collectors.toList());
        // 返回
        return Result.ok(userDTOS);
    }

    // 那个地方不需要降级，因为只有点赞后才能看到点赞列表，点赞后redis就有数据了。 真的能一直有吗？
    @Override
    public Result queryBlogLikesByIdWithFallback(Long id) {
        String key = RedisConstants.BLOG_LIKED_KEY + id;
        Set<String> top5 = null;
        try {
            // 1. 尝试从Redis查询top5的点赞用户
            top5 = stringRedisTemplate.opsForZSet().range(key, 0, 4);
        } catch (Exception e) {
            // 2. 如果出现错误，进行错误兜底处理并记录日志
            log.error("查询Redis点赞排行榜异常, 准备降级到DB查询, blogId: " + id, e);
        }

        // 3. 如果redis没查到数据或发生了异常，降级到db查询
        if (top5 == null || top5.isEmpty()) {
            log.warn("触发降级兜底策略: Redis未命中或异常，从数据库中查询博客[" + id + "]的点赞用户");
            // 注意：由于当前项目数据库并未设计单独的点赞记录表（如 tb_blog_like ），
            // 这里仅作为降级策略的代码结构展示。
            // 实际中应调用：List<Long> dbUserIds = blogLikeMapper.selectTop5LikeUserIds(id);
            // 现模拟数据库未查到点赞关系，返回空集合兜底。
            return Result.ok(Collections.emptyList());
        }

        // 4. Redis查到了，正常解析并查询用户信息
        List<Long> userIds = top5.stream().map(Long::valueOf).collect(Collectors.toList());

        // 数据库查询用户
        List<User> users = userService.lambdaQuery()
                .in(User::getId, userIds)
                .list();

        // 建立 id -> 顺序 映射
        Map<Long, Integer> orderMap = new HashMap<>();
        for (int i = 0; i < userIds.size(); i++) {
            orderMap.put(userIds.get(i), i);
        }

        // 按 Redis 顺序排序
        List<UserDTO> userDTOS = users.stream()
                .sorted(Comparator.comparingInt(u -> orderMap.get(u.getId())))
                .map(user -> BeanUtil.copyProperties(user, UserDTO.class))
                .collect(Collectors.toList());
        // 返回
        return Result.ok(userDTOS);
    }

    @Override
    public Result saveBlog(Blog blog) {
        // 获取登录用户
        UserDTO user = UserHolder.getUser();
        blog.setUserId(user.getId());
        // 保存探店博文
        boolean isSuccess = save(blog);
        if (!isSuccess) {
            return Result.fail("新增笔记失败");
        }
        // O(1) 返回: Outbox消息只存 blogId + userId，粉丝查询和推送完全移至 Consumer
        String businessId = "save-blog:" + blog.getId();
        Map<String, Object> payload = new HashMap<>();
        payload.put("blogId", blog.getId());
        payload.put("userId", user.getId());
        payload.put("createTime", System.currentTimeMillis());

        outboxEventPublisher.publish(KafkaTopics.BLOG_PUSH, businessId, "save-blog:" + blog.getId(),
                "BLOG_PUSH_FANS", payload);
        log.info("Blog push event sent to OUTBOX, blogId={}, authorId={}", blog.getId(), user.getId());
        return Result.ok(blog.getId());

        // // 推送笔记给所有粉丝
        // for (Follow follow : follows) {
        //     Long userId = follow.getUserId();
        //     // 推送
        //     String key = "feed:" + userId;
        //     stringRedisTemplate.opsForZSet().add(key, blog.getId().toString(), System.currentTimeMillis());
        // }
        // // 返回id
        // return Result.ok(blog.getId());
    }
    
    @Override
    public Result queryBlogOfFollow(Long max, Integer offset) {
        // 获取当前用户
        UserDTO user = UserHolder.getUser();
        // 查询收件箱
        String key = "feed:" + user.getId();
        Set<ZSetOperations.TypedTuple<String>> typedTuples = stringRedisTemplate.opsForZSet()
                .reverseRangeByScoreWithScores(key, 0, max, offset, 2);
        // 非空判断
        if (typedTuples == null || typedTuples.isEmpty()) {
            return Result.ok();
        }
        // 解析数据 blogId minTime offset
        List<Long> ids = new ArrayList<>(typedTuples.size());
        long minTime = 0;
        int os = 1;
        for (ZSetOperations.TypedTuple<String> typedTuple : typedTuples) {
            // 获取id
            String blogId = typedTuple.getValue();
            ids.add(Long.valueOf(blogId));
            long time = typedTuple.getScore().longValue();
            if (time == minTime) {
                os++;
            } else {
                minTime = time;
                os = 1;
            }
        }
        // 根据 查询blog
        List<Blog> blogs = new ArrayList<>(ids.size());
        for (Long id : ids) {
            Blog blog = getById(id);
            blogs.add(blog);
        }
        blogs.forEach(this::isBlogLiked);
        // 封装 返回
        ScrollResult scrollResult = new ScrollResult();
        scrollResult.setList(blogs);
        scrollResult.setOffset(os);
        scrollResult.setMinTime(minTime);
        return Result.ok(scrollResult);
    }



    public Result my_queryBlogOfFollow(Long max, Integer offset) {
        // 获取当前用户
        UserDTO user = UserHolder.getUser();
        // 查询收件箱
        String key = "feed:" + user.getId();
        Set<ZSetOperations.TypedTuple<String>> typedTuples = stringRedisTemplate.opsForZSet()
                .reverseRangeByScoreWithScores(key, 0, max, offset, 2);
        // 非空判断
        if (typedTuples == null || typedTuples.isEmpty()) {
            return Result.ok();
        }
        // 解析数据 blogId minTime offset
        List<Long> ids = new ArrayList<>(typedTuples.size());
        long minTime = 0;
        int os = 1;
        for (ZSetOperations.TypedTuple<String> typedTuple : typedTuples) {
            // 获取id
            String blogId = typedTuple.getValue();
            ids.add(Long.valueOf(blogId));
            long time = typedTuple.getScore().longValue();
            if (time == minTime) {
                os++;
            } else {
                minTime = time;
                os = 1;
            }
        }
        // // 根据 查询blog
        // List<Blog> blogs = new ArrayList<>(ids.size());
        // for (Long id : ids) {
        //     Blog blog = getById(id);
        //     blogs.add(blog);
        // }

        // 解决N+1问题：批次查询DB
        List<Blog> blogs = batchQueryBlogsWithCacheAndOrder(ids);
        batchFillBlogUserInfo(blogs);
        batchIsBlogLiked(blogs);

        blogs.forEach(this::isBlogLiked);
        // 封装 返回
        ScrollResult scrollResult = new ScrollResult();
        scrollResult.setList(blogs);
        scrollResult.setOffset(os);
        scrollResult.setMinTime(minTime);
        return Result.ok(scrollResult);
    }

    private List<Blog> my_batchQueryBlogsWithCacheAndOrder(List<Long> ids) {
        if(ids.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> cacheKeys = ids.stream().map(id -> CACHE_BLOG_KEY + id).collect(Collectors.toList());
        List<String> cacheJson = stringRedisTemplate.opsForValue().multiGet(cacheKeys);
        List<Blog> result = new ArrayList<>(ids.size());
        List<Long> missIds = new ArrayList<>();
        Map<Long, Blog> blogMap = new HashMap<>();

        for(int i = 0; i < ids.size() ;i ++) {
            Long id = ids.get(i);
            String json = cacheJson != null ? cacheJson.get(i) : null;
            if (StrUtil.isNotBlank(json)) {
                Blog blog = JSONUtil.toBean(json, Blog.class);
                blogMap.put(id, blog);
            } else {
                missIds.add(id);
            }
        }

        // 第二步：未命中缓存的，批量查DB，解决 MySQL N+1
        if (!missIds.isEmpty()) {
            // MyBatis-Plus 批量查询：SELECT * FROM blog WHERE id IN (...)
            List<Blog> dbBlogs = listByIds(missIds);
            Map<Long, Blog> missedBlogMap = new HashMap<>();
            
            // 1. 先组装批量写入的key-value map，用于multiSet
            Map<String, String> cacheKeyValueMap = new HashMap<>(dbBlogs.size());
            // 2. 存储key和对应的TTL，用于后续批量设置过期时间
            Map<String, Long> keyTTLMap = new HashMap<>(dbBlogs.size());
            Random random = new Random();

            // 遍历DB结果，组装数据，不做Redis操作
            for (Blog blog : dbBlogs) {
                Long blogId = blog.getId();
                String cacheKey = RedisConstants.CACHE_BLOG_KEY + blogId;
                String json = JSONUtil.toJsonStr(blog);
                // 放入批量写入map
                cacheKeyValueMap.put(cacheKey, json);
                // 放入blogMap，用于后续顺序组装
                blogMap.put(blogId, blog);
                // 生成随机TTL：30分钟基础 + 0~5分钟随机，防缓存雪崩
                long ttl = 30L * 60 + random.nextInt(5 * 60);
                keyTTLMap.put(cacheKey, ttl);
            }

        // 3. 核心：multiSet 批量写入，仅1次网络IO
        stringRedisTemplate.opsForValue().multiSet(cacheKeyValueMap);

        // 4. 核心：Pipeline 批量设置TTL，仅1次网络IO
        stringRedisTemplate.executePipelined(new SessionCallback<Object>() {
            @Override
            public Object execute(org.springframework.data.redis.core.RedisOperations operations) throws org.springframework.dao.DataAccessException {
                for (Map.Entry<String, Long> entry : keyTTLMap.entrySet()) {
                    operations.expire(entry.getKey(), entry.getValue(), TimeUnit.MINUTES);
                }
                return null; // 固定返回null，Pipeline要求
            }
        });
        }

        for (Long id : ids) {
            Blog blog = blogMap.get(id);
            if (blog != null) { // 过滤掉可能已删除的blog
                result.add(blog);
            }
        }
        return result;
    }


    @Override
    public Result queryBlogOfFollow_optimized(Long max, Integer offset) {
        // 1. 获取当前用户（补充非空校验）
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            return Result.ok();
        }

        // 2. 查询Redis收件箱（原有逻辑保持不变）
        String key = "feed:" + user.getId();
        Set<ZSetOperations.TypedTuple<String>> typedTuples = stringRedisTemplate.opsForZSet()
                .reverseRangeByScoreWithScores(key, 0, max, offset, 2);
        if (typedTuples == null || typedTuples.isEmpty()) {
            return Result.ok();
        }

        // 3. 解析数据（原有逻辑保持不变）
        List<Long> ids = new ArrayList<>(typedTuples.size());
        long minTime = 0;
        int os = 1;
        for (ZSetOperations.TypedTuple<String> typedTuple : typedTuples) {
            String blogId = typedTuple.getValue();
            ids.add(Long.valueOf(blogId));
            long time = typedTuple.getScore().longValue();
            if (time == minTime) {
                os++;
            } else {
                minTime = time;
                os = 1;
            }
        }

        // 4. 【核心优化1】批量查询Blog + 保序 + 利用缓存
        List<Blog> blogs = batchQueryBlogsWithCacheAndOrder(ids);

        // 5. 【核心优化2】批量查询用户信息（避免循环查用户表）
        batchFillBlogUserInfo(blogs);

        // 6. 【核心优化3】批量查询点赞状态（Redis Pipeline 解决 第三个 N+1）
        batchIsBlogLiked(blogs);

        // 7. 封装返回
        ScrollResult scrollResult = new ScrollResult();
        scrollResult.setList(blogs);
        scrollResult.setOffset(os);
        scrollResult.setMinTime(minTime);
        return Result.ok(scrollResult);
    }

    /**
     * 批量查询Blog：
     * 1. 优先从缓存获取（Redis MGET 解决 Redis N+1）
     * 2. 未命中的批量查DB
     * 3. 保证结果顺序与ids一致，使用普通的TTL+随机过期防雪崩
     */
    private List<Blog> batchQueryBlogsWithCacheAndOrder(List<Long> ids) {
        if (ids.isEmpty()) {
            return Collections.emptyList();
        }

        // 第一步：批量查缓存（Redis MGET）
        List<String> cacheKeys = ids.stream()
                .map(id -> RedisConstants.CACHE_BLOG_KEY + id)
                .collect(Collectors.toList());
        List<String> cachedJsons = stringRedisTemplate.opsForValue().multiGet(cacheKeys);

        List<Blog> result = new ArrayList<>(ids.size());
        List<Long> missIds = new ArrayList<>();
        Map<Long, Blog> blogMap = new HashMap<>();

        for (int i = 0; i < ids.size(); i++) {
            Long id = ids.get(i);
            String json = cachedJsons != null ? cachedJsons.get(i) : null;
            if (StrUtil.isNotBlank(json)) {
                Blog blog = JSONUtil.toBean(json, Blog.class);
                blogMap.put(id, blog);
            } else {
                missIds.add(id);
            }
        }

        // 第二步：未命中缓存的，批量查DB，解决 MySQL N+1
        if (!missIds.isEmpty()) {
            // MyBatis-Plus 批量查询：SELECT * FROM blog WHERE id IN (...)
            List<Blog> dbBlogs = listByIds(missIds);
            
            // DB结果回写缓存，并放入Map
            for (Blog blog : dbBlogs) {
                if (blog != null) {
                    blogMap.put(blog.getId(), blog);
                    String json = JSONUtil.toJsonStr(blog);
                    // 写入Redis，设置随机TTL时间 (30分钟 + 0~5分钟随机)，防缓存雪崩
                    long ttl = 30L * 60 + new Random().nextInt(5 * 60);
                    stringRedisTemplate.opsForValue().set(
                            RedisConstants.CACHE_BLOG_KEY + blog.getId(), 
                            json, 
                            ttl, 
                            TimeUnit.SECONDS
                    );
                }
            }
        }

        // 第三步：按Redis返回的id顺序组装结果（保证有序）
        for (Long id : ids) {
            Blog blog = blogMap.get(id);
            if (blog != null) { // 过滤掉可能已删除的blog
                result.add(blog);
            }
        }
        return result;
    }

    /**
     * 批量查询并填充Blog的作者信息（将N次用户查询降为1次）
     */
    private void batchFillBlogUserInfo(List<Blog> blogs) {
        if (blogs.isEmpty()) {
            return;
        }

        // 1. 收集所有需要查询的用户id
        Set<Long> userIds = blogs.stream()
                .map(Blog::getUserId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        if (userIds.isEmpty()) {
            return;
        }

        // 2. 批量查询用户
        List<User> users = userService.listByIds(userIds);
        Map<Long, User> userMap = users.stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        // 3. 填充到Blog中
        for (Blog blog : blogs) {
            User user = userMap.get(blog.getUserId());
            if (user != null) {
                blog.setName(user.getNickName());
                blog.setIcon(user.getIcon());
            }
        }
    }

    private void queryBlogUser(Blog blog) {
        Long userId = blog.getUserId();
        User user = userService.getById(userId);
        blog.setName(user.getNickName());
        blog.setIcon(user.getIcon());
    }

    private void isBlogLiked(Blog blog) {
        // 获取当前登陆用户
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            return;
        }
        Long userId = user.getId();
        // 判断当前用户时候点赞
        String key = RedisConstants.BLOG_LIKED_KEY + blog.getId();
        Double score = stringRedisTemplate.opsForZSet().score(key, userId.toString());
        blog.setIsLike(score != null);
    }

    /**
     * 批量查询并补充Blog的点赞状态（通过 Redis Pipeline 解决第三个 N+1）
     */
    private void batchIsBlogLiked(List<Blog> blogs) {
        UserDTO user = UserHolder.getUser();
        if (user == null || blogs.isEmpty()) {
            return;
        }
        Long userId = user.getId();
        String userIdStr = userId.toString();

        // 1. 使用 Pipeline 批量查询当前用户是否点赞了这些博客
        List<Object> results = stringRedisTemplate.executePipelined(new org.springframework.data.redis.core.SessionCallback<Object>() {
            @Override
            public Object execute(org.springframework.data.redis.core.RedisOperations operations) throws org.springframework.dao.DataAccessException {
                for (Blog blog : blogs) {
                    String key = RedisConstants.BLOG_LIKED_KEY + blog.getId();
                    operations.opsForZSet().score(key, userIdStr);
                }
                return null; // 必须返回null
            }
        });

        // 2. 将查询结果回填到 Blog 实体
        for (int i = 0; i < blogs.size(); i++) {
            Blog blog = blogs.get(i);
            Object score = results.get(i);
            blog.setIsLike(score != null);
        }
    }

}
