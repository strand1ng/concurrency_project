package com.hmdp.cache.sync;

import com.hmdp.cache.CacheFacade;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.adapter.MessageListenerAdapter;

/**
 * Redis Pub/Sub 配置 —— 跨节点缓存同步。
 * 两个频道：
 *   1. cache:evict           → 淘汰 L1 Caffeine 缓存（CacheFacade）
 *   2. follow:bitmap:invalidate → 失效热点用户 Bitmap 本地缓存（HotUserBitmapCache）
 *
 * 一致性级别：最终一致 (eventual consistency)
 * 兜底：Pub/Sub 消息不持久化，丢失时靠各节点自身 TTL 自然过期
 */
@Configuration
public class PubSubSyncConfig {

    private static final String EVICT_CHANNEL = "cache:evict";
    private static final String BITMAP_INVALIDATE_CHANNEL = "follow:bitmap:invalidate";

    @Bean
    RedisMessageListenerContainer pubSubContainer(
            RedisConnectionFactory connectionFactory,
            MessageListenerAdapter cacheEvictAdapter,
            MessageListenerAdapter bitmapInvalidateAdapter) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(cacheEvictAdapter, new ChannelTopic(EVICT_CHANNEL));
        container.addMessageListener(bitmapInvalidateAdapter, new ChannelTopic(BITMAP_INVALIDATE_CHANNEL));
        return container;
    }

    @Bean
    MessageListenerAdapter cacheEvictAdapter(CacheFacade cacheFacade) {
        return new MessageListenerAdapter(cacheFacade, "onCacheEvictMessage");
    }

    @Bean
    MessageListenerAdapter bitmapInvalidateAdapter(HotUserBitmapCache hotUserBitmapCache) {
        return new MessageListenerAdapter(hotUserBitmapCache, "onInvalidateMessage");
    }
}
