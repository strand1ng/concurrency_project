package com.hmdp.repository;

import com.hmdp.entity.es.ShopDoc;
import org.springframework.data.elasticsearch.repository.ElasticsearchRepository;

/**
 * 商铺 ES Repository，提供基础 CRUD。
 * 复杂查询通过 ElasticsearchRestTemplate 构建 NativeSearchQuery。
 */
public interface ShopDocRepository extends ElasticsearchRepository<ShopDoc, Long> {
}
