package com.hmdp.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.cache.CacheFacade;
import com.hmdp.cache.CacheOptions;
import com.hmdp.cache.CacheService;
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IShopService;
import com.hmdp.utils.SystemConstants;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;

import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.*;

@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private CacheService cacheService;
    @Resource
    private CacheFacade cacheFacade;

    private static final CacheOptions SHOP_CACHE_OPTIONS = CacheOptions.builder()
            .redisTtl(30, TimeUnit.MINUTES)
            .localTtl(5, TimeUnit.MINUTES)
            .nullValueTtl(2, TimeUnit.MINUTES)
            .enablePenetrationGuard(true)
            .enableBreakdownGuard(true)
            .enableAvalancheGuard(true)
            .build();

    @Override
    public Result queryById(Long id) {
        Shop shop = cacheService.get(
                CACHE_SHOP_KEY, id, Shop.class,
                this::getById,
                SHOP_CACHE_OPTIONS);
        return shop != null ? Result.ok(shop) : Result.fail("店铺不存在");
    }

   
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Result update(Shop shop) {
        if (shop.getId() == null) return Result.fail("id不能为空");
        String key = CACHE_SHOP_KEY + shop.getId();
        
        // Double Delete：删缓存 → 更新DB → 延迟 → 再删
        cacheFacade.doubleDelete(key, () -> updateById(shop), 200);
        return Result.ok();
    }

    @Override
    public Result queryShopByType(Integer typeId, Integer current, Double x, Double y) {
        // 判断是否需要坐标查询
        if (x == null || y == null) {
            // 不需要坐标查询
            Page<Shop> page = lambdaQuery()
                    .eq(Shop::getTypeId, typeId)
                    .page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));
            return Result.ok(page.getRecords());
        }
        // 计算分页参数
        int from = (current - 1) * SystemConstants.MAX_PAGE_SIZE;
        int end = current * SystemConstants.MAX_PAGE_SIZE;
        // 查询redis 距离排序 分页
        String key = SHOP_GEO_KEY + typeId;
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = stringRedisTemplate.opsForGeo()
                .search(key, GeoReference.fromCoordinate(x, y), new Distance(5000),
                        RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().limit(end));
        // 解析出id
        if (results == null) {
            return Result.ok(Collections.emptyList());
        }
        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> content = results.getContent();
        if (content.size() < from) {
            // 没有下一页
            return Result.ok();
        }
        // 截取
        List<Long> ids = new ArrayList<>(content.size());
        Map<String, Distance> distanceMap = new HashMap<>();
        content.stream().skip(from).forEach(result -> {
            // 店铺id
            String shopId = result.getContent().getName();
            ids.add(Long.valueOf(shopId));
            // 距离
            Distance distance = result.getDistance();
            distanceMap.put(shopId, distance);
        });
        // 根据id查询shop
        String join = StrUtil.join(",", ids);
        List<Shop> shopList = lambdaQuery().in(Shop::getId, ids).last("order by field(id," + join + ")").list();
        for (Shop shop : shopList) {
            shop.setDistance(distanceMap.get(shop.getId().toString()).getValue());
        }
        return Result.ok(shopList);
    }

}