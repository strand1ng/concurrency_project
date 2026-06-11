package com.hmdp.entity.es;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;
import org.springframework.data.elasticsearch.annotations.GeoPointField;
import org.springframework.data.elasticsearch.core.geo.GeoPoint;

/**
 * 商铺 ES 文档（indexName=shop）。
 * 中文分词: IK Analyzer（ik_max_word 索引 / ik_smart 搜索）。
 * 分片/副本通过 ES 索引模板管理，不在此处硬编码。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(indexName = "shop")
public class ShopDoc {

    @Id
    private Long id;

    @Field(type = FieldType.Text, analyzer = "ik_max_word", searchAnalyzer = "ik_smart")
    private String name;

    @Field(type = FieldType.Long)
    private Long typeId;

    @Field(type = FieldType.Text, analyzer = "ik_max_word", searchAnalyzer = "ik_smart")
    private String area;

    @Field(type = FieldType.Text, analyzer = "ik_max_word", searchAnalyzer = "ik_smart")
    private String address;

    @Field(type = FieldType.Integer)
    private Integer score;

    @Field(type = FieldType.Long)
    private Long avgPrice;

    @Field(type = FieldType.Integer)
    private Integer sold;

    @Field(type = FieldType.Integer)
    private Integer comments;

    @Field(type = FieldType.Keyword)
    private String openHours;

    /** 不参与索引，仅存储返回 */
    @Field(type = FieldType.Keyword, index = false)
    private String images;

    @GeoPointField
    private GeoPoint location;

    // ──────────── 构造方法 ────────────

    public static ShopDoc of(com.hmdp.entity.Shop shop) {
        ShopDocBuilder builder = ShopDoc.builder()
                .id(shop.getId())
                .name(shop.getName())
                .typeId(shop.getTypeId())
                .area(shop.getArea())
                .address(shop.getAddress())
                .score(shop.getScore())
                .avgPrice(shop.getAvgPrice())
                .sold(shop.getSold())
                .comments(shop.getComments())
                .openHours(shop.getOpenHours())
                .images(shop.getImages());

        if (shop.getX() != null && shop.getY() != null) {
            builder.location(new GeoPoint(shop.getY(), shop.getX()));
        }
        return builder.build();
    }
}
