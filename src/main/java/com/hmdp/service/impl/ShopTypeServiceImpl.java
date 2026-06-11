package com.hmdp.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.cache.CacheOptions;
import com.hmdp.cache.CacheService;
import com.hmdp.dto.Result;
import com.hmdp.entity.ShopType;
import com.hmdp.mapper.ShopTypeMapper;
import com.hmdp.service.IShopTypeService;
import com.hmdp.utils.RedisConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;

import java.util.List;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class ShopTypeServiceImpl extends ServiceImpl<ShopTypeMapper, ShopType> implements IShopTypeService {
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    // 1. 注入你的多路缓存服务（必须加）
    @Resource
    private CacheService cacheService;

    // 2. 修正拼写错误：TYPW -> TYPE
    private static final CacheOptions SHOP_TYPE_CACHE_OPTIONS = CacheOptions.builder()
            .redisTtl(30, TimeUnit.MINUTES)
            .localTtl(5, TimeUnit.MINUTES)
            .nullValueTtl(2, TimeUnit.MINUTES)
            .enablePenetrationGuard(true)
            .enableBreakdownGuard(true)
            .enableAvalancheGuard(true)
            .build();

    @Override
    @SuppressWarnings("unchecked")
    public Result getTypeList() {
        String typeKey = RedisConstants.CACHE_TYPE_KEY;
        // List<ShopType> typeList = queryWithMultiLevelCache(typeKey);
        List<ShopType> typeList = cacheService.get("", typeKey, List.class, id -> lambdaQuery().orderByAsc(ShopType::getSort).list(),SHOP_TYPE_CACHE_OPTIONS);
        if (typeList == null || typeList.isEmpty()) {
            return Result.fail("发生错误");
        }
        return Result.ok(typeList);
    }

    private List<ShopType> queryWithMultiLevelCache(String key) {
        String json = stringRedisTemplate.opsForValue().get(key);
        if (json != null && !json.isEmpty()) {
            return cn.hutool.json.JSONUtil.toList(json, ShopType.class);
        }
        List<ShopType> typeList = lambdaQuery().orderByAsc(ShopType::getSort).list();
        if (typeList != null && !typeList.isEmpty()) {
            stringRedisTemplate.opsForValue().set(key, cn.hutool.json.JSONUtil.toJsonStr(typeList), 30L, TimeUnit.MINUTES);
        }
        return typeList;
    }
}
