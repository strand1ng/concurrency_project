# Elasticsearch 商铺全文搜索 — 完整设计与实现

> 将原有的 MyBatis-Plus `LIKE` 模糊搜索升级为 Elasticsearch 7.17 全文检索，
> 支持 IK 中文分词、多字段加权匹配、多维过滤、地理搜索、高亮、自动补全。

---

## 一、架构总览

```
┌──────────────────────────────────────────────────────┐
│  ShopController                                      │
│  GET /shop/search    全文搜索                         │
│  GET /shop/suggest   搜索建议                         │
│  POST /shop/es/sync  全量同步                         │
│  POST /shop          新增→增量同步 ES                  │
│  PUT  /shop          更新→增量同步 ES                  │
└──────────┬───────────────────────────────────────────┘
           │
           ▼
┌──────────────────────────────────────────────────────┐
│  ShopSearchServiceImpl                               │
│                                                      │
│  search()  ─→ buildSearchJson() ─→ RestClient ─→ ES  │
│  suggest() ─→ NativeSearchQueryBuilder ─→ ES         │
│  fullSync() ─→ ShopDocRepository.saveAll()           │
│  indexShop() ─→ save()                               │
└──────────┬───────────────────────────────────────────┘
           │
           ▼
┌──────────────────────────────────────────────────────┐
│  Elasticsearch 7.17 (IK Analyzer)                    │
│  index: shop (自动创建)                                │
│                                                      │
│  同步链路:                                            │
│  MySQL INSERT/UPDATE ─→ indexShop() ─→ ES            │
│  MySQL SELECT ALL   ─→ fullSync()   ─→ ES            │
└──────────────────────────────────────────────────────┘
```

---

## 二、文件清单

### 新建文件（6 个）

| 文件 | 包/路径 | 职责 |
|------|---------|------|
| `ShopDoc.java` | `entity.es` | ES 文档模型，IK 分词 + GeoPoint |
| `ShopDocRepository.java` | `repository` | Spring Data ES Repository（CRUD） |
| `ElasticsearchConfig.java` | `config` | `@EnableElasticsearchRepositories` 扫描 |
| `ShopSearchQuery.java` | `dto` | 搜索请求参数 DTO（Builder 模式） |
| `IShopSearchService.java` | `service` | 搜索服务接口 |
| `ShopSearchServiceImpl.java` | `service.impl` | 搜索服务实现（~280 行） |

### 修改文件（3 个）

| 文件 | 修改内容 |
|------|---------|
| `pom.xml` | 新增 `spring-boot-starter-data-elasticsearch` |
| `application.yaml` | 新增 `spring.elasticsearch.rest.uris` 配置 |
| `ShopController.java` | 新增 3 个端点 + save/update 中增量同步 ES |

---

## 三、ES 索引设计

### 3.1 文档模型 — `ShopDoc`

```java
@Document(indexName = "shop")
public class ShopDoc {
    @Id
    private Long id;

    @Field(type = FieldType.Text, analyzer = "ik_max_word", searchAnalyzer = "ik_smart")
    private String name;          // 商铺名称（全文检索，权重 ×3）

    @Field(type = FieldType.Long)
    private Long typeId;          // 商铺类型 ID（Term 过滤）

    @Field(type = FieldType.Text, analyzer = "ik_max_word", searchAnalyzer = "ik_smart")
    private String area;          // 商圈（全文检索，权重 ×2）

    @Field(type = FieldType.Text, analyzer = "ik_max_word", searchAnalyzer = "ik_smart")
    private String address;       // 地址（全文检索）

    @Field(type = FieldType.Integer)
    private Integer score;        // 评分 1-5 × 10（Range 过滤 + 排序）

    @Field(type = FieldType.Long)
    private Long avgPrice;        // 均价（Range 过滤 + 排序）

    @Field(type = FieldType.Integer)
    private Integer sold;         // 销量（排序）

    @Field(type = FieldType.Integer)
    private Integer comments;     // 评论数

    @Field(type = FieldType.Keyword)
    private String openHours;     // 营业时间

    @Field(type = FieldType.Keyword, index = false)
    private String images;        // 图片 URL（仅存储，不索引）

    @GeoPointField
    private GeoPoint location;    // 经纬度（距离过滤 + 排序）
}
```

### 3.2 IK 分词策略

| 阶段 | 分词器 | 效果示例 |
|------|--------|---------|
| **索引时** | `ik_max_word` | "海底捞火锅" → `海底` `海底捞` `火锅` `捞` `火` `锅` |
| **搜索时** | `ik_smart` | "火锅" → `火锅`（不做冗余切分，提高精度） |

### 3.3 字段权重

搜索关键词时使用 `multi_match`，各字段权重不同：

| 字段 | 权重 | 理由 |
|------|------|------|
| `name` | ×3 | 名称匹配是最强信号 |
| `area` | ×2 | 商圈的信号强度次之 |
| `address` | ×1 | 地址匹配为辅助信号 |

### 3.4 MySQL → ES 映射

```java
public static ShopDoc of(Shop shop) {
    return ShopDoc.builder()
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
        .images(shop.getImages())
        .location(new GeoPoint(shop.getY(), shop.getX()))  // lat, lon
        .build();
}
```

---

## 四、搜索查询设计

### 4.1 查询参数 — `ShopSearchQuery`

| 参数 | 类型 | 默认值 | 说明 |
|------|------|--------|------|
| `keyword` | String | — | 全文检索关键词（name + area + address） |
| `typeId` | Long | — | 按商铺类型过滤 |
| `minPrice` | Long | — | 最低价格 |
| `maxPrice` | Long | — | 最高价格 |
| `minScore` | Integer | — | 最低评分（如 35 = 3.5 分） |
| `sortBy` | SortBy | `RELEVANCE` | 排序方式 |
| `lng` | Double | — | 经度 |
| `lat` | Double | — | 纬度 |
| `distance` | Integer | 5000 | 搜索半径（米） |
| `highlight` | boolean | true | 是否高亮 |
| `page` | int | 1 | 页码 |
| `size` | int | 10 | 每页条数 |

**排序方式枚举：**

| 值 | 说明 |
|----|------|
| `RELEVANCE` | 按相关性评分（默认） |
| `SCORE` | 按评分降序 |
| `SOLD` | 按销量降序 |
| `DISTANCE` | 按距离升序（需传 lng/lat） |
| `PRICE_ASC` | 按价格升序 |
| `PRICE_DESC` | 按价格降序 |

### 4.2 生成的 ES 查询 JSON

#### 场景 1：关键词搜索 "火锅"

```json
{
  "query": {
    "bool": {
      "must": [{
        "multi_match": {
          "query": "火锅",
          "fields": ["name^3", "area^2", "address"]
        }
      }]
    }
  },
  "from": 0,
  "size": 5,
  "highlight": {
    "fields": {
      "name": {"fragment_size": 50, "number_of_fragments": 1},
      "area": {"fragment_size": 50, "number_of_fragments": 1}
    }
  }
}
```

#### 场景 2：关键词 + 类型过滤 + 评分过滤 + 距离排序

```json
{
  "query": {
    "bool": {
      "must": [{
        "multi_match": {
          "query": "火锅",
          "fields": ["name^3", "area^2", "address"]
        }
      }],
      "filter": [
        {"term": {"typeId": 1}},
        {"range": {"score": {"gte": 35}}},
        {"geo_distance": {"distance": "3000m", "location": {"lat": 30.3, "lon": 120.15}}}
      ]
    }
  },
  "from": 0,
  "size": 10,
  "sort": [{"_geo_distance": {"location": {"lat": 30.3, "lon": 120.15}, "order": "asc", "unit": "m"}}],
  "highlight": { ... }
}
```

#### 场景 3：无关键词（全量查询 + 过滤器）

```json
{
  "query": {
    "bool": {
      "must": [{"match_all": {}}],
      "filter": [
        {"term": {"typeId": 1}},
        {"range": {"avgPrice": {"gte": 50, "lte": 200}}}
      ]
    }
  },
  "from": 0,
  "size": 10,
  "sort": [{"score": "desc"}]
}
```

### 4.3 搜索建议（Auto-Complete）

使用 `match_phrase_prefix` 查询，实现"边输入边提示"：

```json
{
  "query": {
    "match_phrase_prefix": {
      "name": "火"
    }
  },
  "_source": ["name", "id"],
  "from": 0,
  "size": 5
}
```

**示例效果：** 输入 "火" → 返回 "海底捞**火锅**"、"羊老三...炭**火锅**"

---

## 五、API 接口

### 5.1 全文搜索

```
GET /shop/search
```

**请求示例：**

```bash
# 基础关键词搜索
curl -G "http://localhost:8081/shop/search" \
  --data-urlencode "keyword=火锅" \
  --data-urlencode "page=1" \
  --data-urlencode "size=5"

# 多维度过滤 + 距离排序
curl -G "http://localhost:8081/shop/search" \
  --data-urlencode "keyword=火锅" \
  --data-urlencode "typeId=1" \
  --data-urlencode "minScore=35" \
  --data-urlencode "minPrice=50" \
  --data-urlencode "maxPrice=200" \
  --data-urlencode "sortBy=distance" \
  --data-urlencode "lng=120.15" \
  --data-urlencode "lat=30.3" \
  --data-urlencode "distance=3000"

# 全量查询（无 keyword）
curl "http://localhost:8081/shop/search?page=1&size=10"
```

**响应格式：**

```json
{
  "success": true,
  "data": {
    "total": 2,
    "page": 1,
    "size": 5,
    "results": [
      {
        "id": 5,
        "name": "海底捞<em>火锅</em>(水晶城购物中心店）",
        "typeId": 1,
        "area": "大关",
        "address": "上塘路458号水晶城购物中心F6",
        "score": 49,
        "avgPrice": 104,
        "sold": 4125,
        "comments": 2764,
        "_score": 4.798
      }
    ]
  }
}
```

### 5.2 搜索建议

```
GET /shop/suggest?prefix={prefix}&size={size}
```

**请求示例：**

```bash
curl -G "http://localhost:8081/shop/suggest" \
  --data-urlencode "prefix=火" \
  --data-urlencode "size=5"
```

**响应：**

```json
{
  "success": true,
  "data": [
    {"id": 5, "name": "海底捞火锅(水晶城购物中心店）"},
    {"id": 9, "name": "羊老三羊蝎子牛仔排北派炭火锅(运河上街店)"}
  ]
}
```

### 5.3 全量同步

```
POST /shop/es/sync
```

一次性将 MySQL `tb_shop` 全量数据写入 ES。通常在首次部署或数据修复时手动调用。

### 5.4 增量同步（自动）

商铺新增/更新时，Controller 自动调用 `indexShop()` 同步到 ES：

```java
@PostMapping
public Result saveShop(@RequestBody Shop shop) {
    shopService.save(shop);
    shopSearchService.indexShop(shop);  // 增量同步
    return Result.ok();
}
```

---

## 六、查询执行流程（关键实现细节）

### 6.1 为什么用 RestClient 而非 ElasticsearchRestTemplate

Spring Data ES 的 `ElasticsearchRestTemplate`/`NativeSearchQueryBuilder` 在 `multiMatchQuery` + `HighlightBuilder` 组合场景下，与 ES 7.17 的 XContent 序列化存在兼容性问题（`failed to parse field [must]`）。

**解决方案：** 使用 `RestHighLevelClient.getLowLevelClient()` 获取底层 `RestClient`，手动拼接与 curl 验证一致的 JSON 字符串发送请求，完全绕过 Spring Data ES 的 Query 转换层。

```java
RestClient lowLevelClient = restHighLevelClient.getLowLevelClient();
Request request = new Request("POST", "/shop/_search");
request.setJsonEntity(json);                    // 手动拼接的 JSON
Response response = lowLevelClient.performRequest(request);
```

JSON 解析使用 Jackson `ObjectMapper` 逐字段读取，避免 Spring Data ES 的 `SearchHit` 反序列化问题。

### 6.2 Suggest 仍使用 ElasticsearchRestTemplate

`matchPhrasePrefixQuery` 查询简单（无多层嵌套、无高亮），`NativeSearchQueryBuilder` 可以正常工作，因此保留了该路径。

### 6.3 高亮处理

查询结果中，ES 返回的 `highlight` 字段包含带 `<em>` 标签的高亮片段：

```json
"highlight": {
  "name": ["海底捞<em>火锅</em>(水晶城购物中心店）"]
}
```

前端可直接渲染 `<em>` 标签实现关键词高亮：

```jsx
<span dangerouslySetInnerHTML={{ __html: item.name }} />
```

或者用 CSS 为 `<em>` 设置颜色：`em { color: #e74c3c; font-style: normal; }`

---

## 七、数据同步策略

### 7.1 当前方案

| 同步方式 | 触发时机 | 实现 |
|---------|---------|------|
| **全量同步** | `POST /shop/es/sync` | `shopDocRepository.saveAll()` |
| **增量同步（新增）** | Controller `saveShop()` | `shopDocRepository.save()` |
| **增量同步（更新）** | Controller `updateShop()` | `shopDocRepository.save()` |

### 7.2 生产环境演进路径

当前方案适用于中小规模。随数据量增长，建议以下演进：

**Phase 1（当前）：** Controller 层同步调用 `indexShop()`。简单直接，但 DB 事务回滚时 ES 不回滚（最终一致，TTL 兜底）。

**Phase 2：** Canal binlog 监听 `tb_shop` 变更 → Kafka → 消费端写 ES。项目已集成 Canal + Kafka，代码改动量小。好处：DB 事务提交后才触发，不会因 ES 失败影响业务。

**Phase 3：** 对高 QPS 场景，Canal → Kafka 路径可能出现秒级延迟。对实时性要求高的接口（如商家修改信息后立即搜索），保留 Controller 层同步写入，Canal 做兜底补偿。

---

## 八、部署指南

### 8.1 启动 Elasticsearch

```bash
# 启动 ES 7.17
docker run -d --name es7 \
  -e "discovery.type=single-node" \
  -e "ES_JAVA_OPTS=-Xms512m -Xmx512m" \
  -p 9200:9200 -p 9300:9300 \
  elasticsearch:7.17.15

# 安装 IK 分词器
docker exec -it es7 \
  elasticsearch-plugin install \
  https://github.com/medcl/elasticsearch-analysis-ik/releases/download/v7.17.15/elasticsearch-analysis-ik-7.17.15.zip

# 重启
docker restart es7
```

### 8.2 配置应用

`application.yaml`：

```yaml
spring:
  elasticsearch:
    rest:
      uris: http://127.0.0.1:9200
      connection-timeout: 2s
      read-timeout: 5s
```

### 8.3 初始化步骤

```bash
# 1. 确认 ES 可访问
curl http://127.0.0.1:9200

# 2. 确认 IK 分词器已安装
curl -X POST "http://127.0.0.1:9200/_analyze" \
  -H "Content-Type: application/json" \
  -d '{"analyzer":"ik_max_word","text":"火锅"}'

# 3. 全量同步
curl -X POST http://localhost:8081/shop/es/sync

# 4. 验证搜索
curl -G "http://localhost:8081/shop/search" \
  --data-urlencode "keyword=火锅" \
  --data-urlencode "page=1" \
  --data-urlencode "size=5"
```

---

## 九、关键设计决策

### 9.1 为什么新开 `ShopDoc` 而非复用 `Shop`

ES 文档模型与 DB 模型关注点不同：
- DB 的 `x`/`y`（经纬度分两个字段）在 ES 中应合并为 `GeoPoint`
- DB 的 `images`（逗号分隔字符串）在 ES 中不需要分词索引
- ES 需要 `@Field` 注解精确控制每个字段的分词器、是否索引等

在 Entity 层增加 ES 注解会导致 DB 和 ES 关注点混合，违反单一职责。

### 9.2 为什么不使用 Spring Data ES 的 `NativeSearchQueryBuilder`

在 Spring Data ES 4.4.x（Spring Boot 2.7.x 对应版本）中，`QueryBuilders.multiMatchQuery()` 通过 `NativeSearchQueryBuilder` 构建的查询，经由 `RequestFactory` 转换为 ES `SearchRequest` 时，XContent 序列化存在缺陷（`bool.must.multi_match.field` 的 JSON 结构不兼容 ES 7.17），报错 `failed to parse field [must]`。

直接拼接 JSON 字符串 + `RestClient` 发送彻底绕过了该层，这是编写 ES Java 代码时企业级项目的常见实践——当框架的抽象层引入问题时，回退到 low-level client。

### 9.3 为什么保留双路径（RestClient + ElasticsearchRestTemplate）

| 场景 | 使用方式 | 原因 |
|------|---------|------|
| 全文搜索 | `RestClient`（low-level） | 复杂查询有兼容性问题 |
| 搜索建议 | `ElasticsearchRestTemplate` | 简单查询，框架能正确处理 |
| 数据同步 | `ShopDocRepository` | 单条存取，框架无问题 |

---

## 十、性能考量

| 维度 | 数据 | 说明 |
|------|------|------|
| 索引大小 | ~14 条文档，每个 ~500B | 总计 < 10KB |
| 关键词搜索延迟 | ~80ms | 以 curl 实测为准 |
| 无关键词搜索延迟 | ~30ms | match_all 无计算开销 |
| Suggest 延迟 | ~20ms | 前缀匹配非常快 |
| IK 分词 CPU 开销 | 极低 | 14 条数据，分词几乎无开销 |

**扩展建议：** 商铺数量达万级以上时，建议为 `typeId` 和 `score` 建立 `keyword` 子字段，`avgPrice` 使用 `scaled_float`，`sort` 字段启用 `doc_values`（ES 默认已启用）。

---

> 相关文件索引：
> - ES 文档模型：[entity/es/ShopDoc.java](src/main/java/com/hmdp/entity/es/ShopDoc.java)
> - 搜索实现：[service/impl/ShopSearchServiceImpl.java](src/main/java/com/hmdp/service/impl/ShopSearchServiceImpl.java)
> - 查询参数：[dto/ShopSearchQuery.java](src/main/java/com/hmdp/dto/ShopSearchQuery.java)
> - 控制器：[controller/ShopController.java](src/main/java/com/hmdp/controller/ShopController.java)
