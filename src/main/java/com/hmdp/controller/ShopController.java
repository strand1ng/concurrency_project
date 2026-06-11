package com.hmdp.controller;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.dto.ShopSearchQuery;
import com.hmdp.entity.Shop;
import com.hmdp.service.IShopSearchService;
import com.hmdp.service.IShopService;
import com.hmdp.utils.SystemConstants;
import com.hmdp.utils.limit.LimitPolicy;
import com.hmdp.utils.limit.RateLimit;

import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;

@RestController
@RequestMapping("/shop")
public class ShopController {

    @Resource
    private IShopService shopService;
    @Resource
    private IShopSearchService shopSearchService;

    @GetMapping("/{id}")
    @RateLimit(policy = LimitPolicy.BOTH)
    public Result queryShopById(@PathVariable("id") Long id) {
        return shopService.queryById(id);
    }

    @PostMapping
    public Result saveShop(@RequestBody Shop shop) {
        shopService.save(shop);
        // 增量同步 ES
        shopSearchService.indexShop(shop);
        return Result.ok();
    }

    @PutMapping
    public Result updateShop(@RequestBody Shop shop) {
        Result result = shopService.update(shop);
        // 增量同步 ES
        shop.setId(shop.getId());
        shopSearchService.indexShop(shop);
        return result;
    }

    @GetMapping("/of/type")
    public Result queryShopByType(
            @RequestParam("typeId") Integer typeId,
            @RequestParam(value = "current", defaultValue = "1") Integer current,
            @RequestParam(value = "x", required = false) Double x,
            @RequestParam(value = "y", required = false) Double y) {
        return shopService.queryShopByType(typeId, current, x, y);
    }

    /**
     * 商铺名称模糊搜索（MyBatis-Plus LIKE，旧接口，保持兼容）。
     */
    @GetMapping("/of/name")
    public Result queryShopByName(
            @RequestParam(value = "name", required = false) String name,
            @RequestParam(value = "current", defaultValue = "1") Integer current) {
        Page<Shop> page = shopService.query()
                .like(StrUtil.isNotBlank(name), "name", name)
                .page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));
        return Result.ok(page.getRecords());
    }

    // ═══════════════════════ Elasticsearch 全文搜索 ═══════════════════════

    /**
     * 全文搜索（ES）。
     * 支持：关键词 + 类型/价格/评分过滤 + 地理范围 + 多种排序 + 高亮。
     */
    @GetMapping("/search")
    public Result search(@RequestParam(required = false) String keyword,
                         @RequestParam(required = false) Long typeId,
                         @RequestParam(required = false) Long minPrice,
                         @RequestParam(required = false) Long maxPrice,
                         @RequestParam(required = false) Integer minScore,
                         @RequestParam(defaultValue = "RELEVANCE") String sortBy,
                         @RequestParam(required = false) Double lng,
                         @RequestParam(required = false) Double lat,
                         @RequestParam(defaultValue = "5000") Integer distance,
                         @RequestParam(defaultValue = "true") boolean highlight,
                         @RequestParam(defaultValue = "1") int page,
                         @RequestParam(defaultValue = "10") int size) {
        ShopSearchQuery query = ShopSearchQuery.builder()
                .keyword(keyword).typeId(typeId)
                .minPrice(minPrice).maxPrice(maxPrice).minScore(minScore)
                .sortBy(ShopSearchQuery.SortBy.valueOf(sortBy.toUpperCase()))
                .lng(lng).lat(lat).distance(distance)
                .highlight(highlight).page(page).size(size)
                .build();
        return shopSearchService.search(query);
    }

    /**
     * 搜索自动补全。
     *
     * <pre>
     * GET /shop/suggest?prefix=火&size=5
     * </pre>
     */
    @GetMapping("/suggest")
    public Result suggest(@RequestParam String prefix,
                          @RequestParam(defaultValue = "5") int size) {
        return shopSearchService.suggest(prefix, size);
    }

    /**
     * 全量同步 MySQL → ES（管理接口）。
     */
    @PostMapping("/es/sync")
    public Result fullSync() {
        return shopSearchService.fullSync();
    }
}
