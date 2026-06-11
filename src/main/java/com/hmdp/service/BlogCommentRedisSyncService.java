package com.hmdp.service;

public interface BlogCommentRedisSyncService {

    void syncCommentToRedis(Long id, Long userId, Long blogId, Long parentId, Long answerId,
                            String content, Integer liked, Integer status, Long createTimeMillis);
}
