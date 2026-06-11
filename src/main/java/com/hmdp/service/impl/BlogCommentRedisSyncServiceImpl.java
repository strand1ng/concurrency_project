package com.hmdp.service.impl;

import cn.hutool.json.JSONUtil;
import com.hmdp.service.BlogCommentRedisSyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

import static com.hmdp.utils.RedisConstants.BLOG_COMMENTS_KEY;

@Service
@RequiredArgsConstructor
@Slf4j
public class BlogCommentRedisSyncServiceImpl implements BlogCommentRedisSyncService {

    private final StringRedisTemplate stringRedisTemplate;

    @Override
    public void syncCommentToRedis(Long id, Long userId, Long blogId, Long parentId, Long answerId,
                                   String content, Integer liked, Integer status, Long createTimeMillis) {
        Map<String, Object> commentData = new HashMap<>();
        commentData.put("id", id);
        commentData.put("userId", userId);
        commentData.put("blogId", blogId);
        commentData.put("parentId", parentId);
        commentData.put("answerId", answerId);
        commentData.put("content", content);
        commentData.put("liked", liked);
        commentData.put("status", status);
        commentData.put("createTime", createTimeMillis);

        String json = JSONUtil.toJsonStr(commentData);
        String key = BLOG_COMMENTS_KEY + blogId;
        stringRedisTemplate.opsForZSet().add(key, json, createTimeMillis.doubleValue());
        log.info("Blog comment synced to redis, commentId={}, blogId={}, key={}", id, blogId, key);
    }
}
