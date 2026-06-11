package com.hmdp.service.impl;

import java.util.List;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hmdp.entity.Follow;
import com.hmdp.interfaces.KafkaIdempotent;
import com.hmdp.service.IFollowService;
import com.hmdp.utils.kafka.KafkaConsumerCommitHelper;
import com.hmdp.utils.kafka.KafkaMessageExceptions;
import com.hmdp.utils.kafka.KafkaRetryRouter;
import com.hmdp.utils.kafka.KafkaTopics;
import com.hmdp.utils.kafka.ReliableKafkaMessage;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@RequiredArgsConstructor
@Slf4j
public class BlogPushConsumer {

    private final StringRedisTemplate stringRedisTemplate;
    private final KafkaRetryRouter kafkaRetryRouter;
    private final IFollowService followService;

    private static final String FEED_KEY_PREFIX = "feed:";
    private static final int CURSOR_PAGE_SIZE = 500;

    @KafkaIdempotent(key = "#json.getStr('businessId')", ttl = 3600)
    @KafkaListener(
        topics = KafkaTopics.BLOG_PUSH,
        groupId = "blog-push-send-group",
        containerFactory = "kafkaListenerContainerFactory"
    )
    public void onBlogPush(ConsumerRecord<String, String> record, Consumer<String, String> consumer) {
        String value = record.value();
        ReliableKafkaMessage message = JSONUtil.toBean(value, ReliableKafkaMessage.class);
        String businessId = message.getBusinessId();

        JSONObject payload = JSONUtil.parseObj(message.getPayload());
        try {
            Long blogId = payload.getLong("blogId");
            Long userId = payload.getLong("userId");
            Long createTime = payload.getLong("createTime");

            if (blogId == null || userId == null) {
                throw new KafkaMessageExceptions.BizException("blogId/userId 为空");
            }
            if (createTime == null) {
                createTime = System.currentTimeMillis();
            }

            pushBlogToFansWithCursor(blogId, userId, createTime);
            log.info("[Feed推送] 博客{}推送完成, 作者={}", blogId, userId);
            KafkaConsumerCommitHelper.commit(consumer, record);

        } catch (KafkaMessageExceptions.BizException e) {
            log.error("[Feed推送] 业务异常，已丢弃, businessId={}", businessId, e);
            kafkaRetryRouter.routeAudit(message, payload, e.getMessage());
            KafkaConsumerCommitHelper.commit(consumer, record);
            throw e;

        } catch (Exception e) {
            log.error("[Feed推送] 系统异常，等待Kafka重试, businessId={}", businessId, e);
            kafkaRetryRouter.routeRetry(message, payload);
            throw new KafkaMessageExceptions.RetryableException("Blog push failed", e);
        }
    }

    /**
     * 使用游标分页查询粉丝，分批推送到 Redis ZSet。
     */
    private void pushBlogToFansWithCursor(Long blogId, Long authorId, Long createTime) {
        String blogIdStr = blogId.toString();
        long cursor = 0;
        int totalPushed = 0;

        while (true) {
            LambdaQueryWrapper<Follow> wrapper = new LambdaQueryWrapper<>();
            wrapper.eq(Follow::getFollowUserId, authorId)
                   .gt(Follow::getId, cursor)
                   .orderByAsc(Follow::getId)
                   .last("LIMIT " + CURSOR_PAGE_SIZE);
            List<Follow> fans = followService.list(wrapper);

            if (fans == null || fans.isEmpty()) {
                break;
            }

            for (Follow follow : fans) {
                Long followerId = follow.getUserId();
                if (followerId == null) continue;
                String key = FEED_KEY_PREFIX + followerId;
                stringRedisTemplate.opsForZSet().add(key, blogIdStr, createTime.doubleValue());
            }

            totalPushed += fans.size();
            cursor = fans.get(fans.size() - 1).getId();
            log.info("[Feed推送] 批次推送: blogId={}, batchSize={}, cursor={}, totalPushed={}",
                    blogId, fans.size(), cursor, totalPushed);
        }

        log.info("[Feed推送] 全部完成: blogId={}, totalPushed={}", blogId, totalPushed);
    }
}
