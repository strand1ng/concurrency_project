package com.hmdp.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 商铺搜索请求参数。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ShopSearchQuery {

    /** 搜索关键词（全文检索 name + area + address） */
    private String keyword;

    /** 商铺类型 ID */
    private Long typeId;

    /** 价格区间（分） */
    private Long minPrice;
    private Long maxPrice;

    /** 最低评分（1-5 分 × 10，如 35 = 3.5 分） */
    private Integer minScore;

    /** 排序方式 */
    @Builder.Default
    private SortBy sortBy = SortBy.RELEVANCE;

    /** 附近搜索中心点经度 */
    private Double lng;
    /** 附近搜索中心点纬度 */
    private Double lat;
    /** 搜索半径（米），默认 5000m */
    @Builder.Default
    private Integer distance = 5000;

    /** 高亮匹配关键词 */
    @Builder.Default
    private boolean highlight = true;

    @Builder.Default
    private int page = 1;
    @Builder.Default
    private int size = 10;

    public enum SortBy {
        RELEVANCE,  // _score
        SCORE,      // 评分降序
        SOLD,       // 销量降序
        DISTANCE,   // 距离升序（需传 lng/lat）
        PRICE_ASC,  // 价格升序
        PRICE_DESC  // 价格降序
    }

    /** 是否有地理定位条件 */
    public boolean hasGeo() {
        return lng != null && lat != null;
    }
}
