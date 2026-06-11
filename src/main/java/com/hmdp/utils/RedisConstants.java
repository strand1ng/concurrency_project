package com.hmdp.utils;

public class RedisConstants {
    public static final String LOGIN_CODE_KEY = "login:code:";
    public static final Long LOGIN_CODE_TTL = 2L;
    public static final String LOGIN_USER_KEY = "login:token:";
    public static final Long LOGIN_USER_TTL = 30L;

    public static final Long CACHE_NULL_TTL = 2L;

    public static final Long CACHE_SHOP_TTL = 30L;
    public static final String CACHE_SHOP_KEY = "cache:shop:";
    public static final Long CACHE_HOT_SHOP_TTL = 5L;

    public static final String LOCK_SHOP_KEY = "lock:shop:";
    public static final Long LOCK_SHOP_TTL = 10L;

    public static final String CACHE_TYPE_KEY = "cache:type";

    public static final String CACHE_BLOG_KEY = "cache:blog:";

    public static final String CACHE_VOUCHER_KEY = "cache:voucher:";

    public static final String SECKILL_STOCK_KEY = "seckill:stock:";
    public static final String BLOG_LIKED_KEY = "blog:liked:";
    public static final String FEED_KEY = "feed:";
    public static final String SHOP_GEO_KEY = "shop:geo:";
    public static final String USER_SIGN_KEY = "sign:";

    public static final String SECKILL_RESERVATION = "reservation:";

    // --- 关注体系 ---
    public static final String FOLLOW_SET_KEY = "follows:";
    public static final String FOLLOW_BITMAP_KEY = "follow:bitmap:";
    public static final String FOLLOWERS_COUNT_KEY = "followers:count:";
    public static final String MUTUAL_LIST_CACHE_KEY = "mutual:list:";
    public static final String MUTUAL_COUNT_CACHE_KEY = "mutual:count:";
    public static final Long MUTUAL_LIST_TTL = 10L;
    public static final Long MUTUAL_LIST_NULL_TTL = 1L;
    public static final Long MUTUAL_HOT_LIST_TTL = 60L;
    public static final Long MUTUAL_COUNT_STALE_TTL = 30L;       // 30 秒（降级用）
    public static final Integer MUTUAL_LIST_MAX = 100;
    public static final Long HOT_USER_FOLLOWER_THRESHOLD = 1000L;

    public static final String BLOG_COMMENTS_KEY = "blog:comments:";
    public static final String BLOG_COMMENT_LIKED_KEY = "blog:comment:liked:";
}
