package com.hmdp.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "app.canal")
public class CanalProperties {

    /**
     * Enable the canal subscriber loop.
     */
    private boolean enabled = false;

    /**
     * Canal server host.
     */
    private String host = "127.0.0.1";

    /**
     * Canal server port.
     */
    private int port = 11111;

    /**
     * Canal destination / instance name.
     */
    private String destination = "example";

    /**
     * Canal username.
     */
    private String username = "";

    /**
     * Canal password.
     */
    private String password = "";

    /**
     * Subscribe filter, for example hmdp.tb_seckill_voucher
     */
    private String filter = "hmdp.tb_seckill_voucher";

    /**
     * Batch size for one poll.
     */
    private int batchSize = 100;

    /**
     * Sleep time in milliseconds when no message exists.
     */
    private long idleSleepMs = 1000L;

    /**
     * Backoff in milliseconds after a failure.
     */
    private long reconnectSleepMs = 3000L;

    /**
     * Subscribe filter for the blog comment subscriber.
     */
    private String blogCommentFilter = "hmdp.tb_blog_comments";

    /**
     * Subscribe filter for cache eviction (shop, blog, etc.).
     * Each table follows the convention: tb_xxx → cache key "cache:xxx:".
     */
    private String cacheEvictFilter = "hmdp.tb_shop,hmdp.tb_blog";
}
