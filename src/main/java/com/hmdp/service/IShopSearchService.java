package com.hmdp.service;

import com.hmdp.dto.Result;
import com.hmdp.dto.ShopSearchQuery;
import com.hmdp.entity.Shop;

public interface IShopSearchService {

    /**
     * 全文搜索商铺。
     * 支持: 关键词检索 + 类型/价格/评分过滤 + 地理范围 + 排序 + 高亮。
     */
    Result search(ShopSearchQuery query);

    /**
     * 搜索自动补全（输入前缀 → 推荐商铺名称）。
     */
    Result suggest(String prefix, int size);

    /**
     * 全量同步: MySQL → ES。
     */
    Result fullSync();

    /**
     * 增量: 新增/更新商铺索引。
     */
    void indexShop(Shop shop);

    /**
     * 增量: 删除商铺索引。
     */
    void deleteIndex(Long shopId);
}
