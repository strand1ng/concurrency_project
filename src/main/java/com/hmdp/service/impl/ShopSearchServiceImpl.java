package com.hmdp.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.dto.Result;
import com.hmdp.dto.ShopSearchQuery;
import com.hmdp.entity.Shop;
import com.hmdp.entity.es.ShopDoc;
import com.hmdp.repository.ShopDocRepository;
import com.hmdp.service.IShopSearchService;
import com.hmdp.service.IShopService;
import lombok.extern.slf4j.Slf4j;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.Response;
import org.elasticsearch.client.RestClient;
import org.elasticsearch.client.RestHighLevelClient;
import org.elasticsearch.index.query.QueryBuilders;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.core.ElasticsearchRestTemplate;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.query.NativeSearchQuery;
import org.springframework.data.elasticsearch.core.query.NativeSearchQueryBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
public class ShopSearchServiceImpl implements IShopSearchService {

    @Resource
    private RestHighLevelClient restHighLevelClient;
    @Resource
    private ElasticsearchRestTemplate esTemplate;
    @Resource
    private ShopDocRepository shopDocRepository;
    @Resource
    private IShopService shopService;

    private static final ObjectMapper objectMapper = new ObjectMapper();

    // ═══════════════════════ 全文搜索 ═══════════════════════

    @Override
    public Result search(ShopSearchQuery query) {
        try {
            String json = buildSearchJson(query);
            log.debug("ES query: {}", json);

            // 使用 low-level RestClient 发送原始 JSON（避免 RestHighLevelClient 的 XContent 序列化兼容性问题）
            RestClient lowLevelClient = restHighLevelClient.getLowLevelClient();
            Request request = new Request("POST", "/shop/_search");
            request.setJsonEntity(json);
            Response response = lowLevelClient.performRequest(request);

            // 解析响应
            if (response.getStatusLine().getStatusCode() != HttpStatus.OK.value()) {
                String body = readBody(response);
                return Result.fail("ES error: " + body);
            }
            String body = readBody(response);
            JsonNode root = objectMapper.readTree(body);
            JsonNode hitsNode = root.get("hits");

            List<Map<String, Object>> results = new ArrayList<>();
            for (JsonNode hit : hitsNode.get("hits")) {
                JsonNode source = hit.get("_source");
                Map<String, Object> map = objectMapper.convertValue(source,
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});

                // 注入高亮
                JsonNode hl = hit.get("highlight");
                if (hl != null) {
                    if (hl.has("name") && hl.get("name").size() > 0) {
                        map.put("name", hl.get("name").get(0).asText());
                    }
                    if (hl.has("area") && hl.get("area").size() > 0) {
                        map.put("area", hl.get("area").get(0).asText());
                    }
                }
                // 距离排序值
                JsonNode sort = hit.get("sort");
                if (sort != null && sort.size() > 0 && sort.get(0).isNumber()) {
                    map.put("distanceMeters", Math.round(sort.get(0).asDouble()));
                }
                if (hit.has("_score") && !hit.get("_score").isNull()) {
                    map.put("_score", hit.get("_score").asDouble());
                }
                results.add(map);
            }

            Map<String, Object> responseMap = new HashMap<>();
            responseMap.put("total", hitsNode.get("total").get("value").asLong());
            responseMap.put("page", query.getPage());
            responseMap.put("size", query.getSize());
            responseMap.put("results", results);
            return Result.ok(responseMap);
        } catch (Exception e) {
            log.error("ES search failed. keyword={}", query.getKeyword(), e);
            return Result.fail("搜索失败: " + e.getMessage());
        }
    }

    /**
     * 构建与已验证的 curl 请求完全相同的 JSON 查询。
     */
    private String buildSearchJson(ShopSearchQuery q) {
        StringBuilder json = new StringBuilder();
        json.append("{");

        // query
        json.append("\"query\":{\"bool\":{");
        if (isNotBlank(q.getKeyword())) {
            String escaped = q.getKeyword().trim()
                    .replace("\\", "\\\\").replace("\"", "\\\"");
            json.append("\"must\":[{\"multi_match\":{\"query\":\"")
                .append(escaped)
                .append("\",\"fields\":[\"name^3\",\"area^2\",\"address\"]}}]");
        } else {
            json.append("\"must\":[{\"match_all\":{}}]");
        }

        // filter
        StringBuilder filters = new StringBuilder();
        if (q.getTypeId() != null) {
            filters.append("{\"term\":{\"typeId\":").append(q.getTypeId()).append("}},");
        }
        if (q.getMinScore() != null) {
            filters.append("{\"range\":{\"score\":{\"gte\":").append(q.getMinScore()).append("}}},");
        }
        if (q.getMinPrice() != null && q.getMaxPrice() != null) {
            filters.append("{\"range\":{\"avgPrice\":{\"gte\":").append(q.getMinPrice())
                   .append(",\"lte\":").append(q.getMaxPrice()).append("}}},");
        } else if (q.getMinPrice() != null) {
            filters.append("{\"range\":{\"avgPrice\":{\"gte\":").append(q.getMinPrice()).append("}}},");
        } else if (q.getMaxPrice() != null) {
            filters.append("{\"range\":{\"avgPrice\":{\"lte\":").append(q.getMaxPrice()).append("}}},");
        }
        if (q.hasGeo()) {
            filters.append("{\"geo_distance\":{\"distance\":\"")
                   .append(q.getDistance()).append("m\",\"location\":{\"lat\":")
                   .append(q.getLat()).append(",\"lon\":").append(q.getLng()).append("}}},");
        }
        if (filters.length() > 0) {
            json.append(",\"filter\":[");
            filters.deleteCharAt(filters.length() - 1); // trailing comma
            json.append(filters).append("]");
        }

        json.append("}}"); // close bool, close query

        // from/size
        json.append(",\"from\":").append((q.getPage() - 1) * q.getSize());
        json.append(",\"size\":").append(q.getSize());

        // sort
        appendSortJson(json, q);

        // highlight
        if (q.isHighlight() && isNotBlank(q.getKeyword())) {
            json.append(",\"highlight\":{\"fields\":{")
                .append("\"name\":{\"fragment_size\":50,\"number_of_fragments\":1},")
                .append("\"area\":{\"fragment_size\":50,\"number_of_fragments\":1}}}");
        }

        json.append("}");
        return json.toString();
    }

    private void appendSortJson(StringBuilder json, ShopSearchQuery q) {
        switch (q.getSortBy()) {
            case SCORE:
                json.append(",\"sort\":[{\"score\":\"desc\"}]");
                break;
            case SOLD:
                json.append(",\"sort\":[{\"sold\":\"desc\"}]");
                break;
            case PRICE_ASC:
                json.append(",\"sort\":[{\"avgPrice\":\"asc\"}]");
                break;
            case PRICE_DESC:
                json.append(",\"sort\":[{\"avgPrice\":\"desc\"}]");
                break;
            case DISTANCE:
                if (q.hasGeo()) {
                    json.append(",\"sort\":[{\"_geo_distance\":{\"location\":{\"lat\":")
                        .append(q.getLat()).append(",\"lon\":").append(q.getLng())
                        .append("},\"order\":\"asc\",\"unit\":\"m\"}}]");
                }
                break;
            default: break;
        }
    }

    private String readBody(Response response) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.getEntity().getContent(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }

    // ═══════════════════════ 搜索建议 ═══════════════════════

    @Override
    public Result suggest(String prefix, int size) {
        if (prefix == null || prefix.trim().isEmpty()) {
            return Result.ok(Collections.emptyList());
        }
        NativeSearchQuery query = new NativeSearchQueryBuilder()
                .withQuery(QueryBuilders.matchPhrasePrefixQuery("name", prefix.trim()))
                .withFields("name", "id")
                .withPageable(PageRequest.of(0, size))
                .build();

        SearchHits<ShopDoc> hits = esTemplate.search(query, ShopDoc.class);
        List<Map<String, Object>> results = new ArrayList<>();
        for (SearchHit<ShopDoc> hit : hits) {
            Map<String, Object> item = new HashMap<>();
            item.put("id", hit.getContent().getId());
            item.put("name", hit.getContent().getName());
            results.add(item);
        }
        return Result.ok(results);
    }

    // ═══════════════════════ 数据同步 ═══════════════════════

    @Override
    public Result fullSync() {
        List<Shop> shops = shopService.list();
        if (shops.isEmpty()) {
            return Result.ok(0);
        }
        List<ShopDoc> docs = shops.stream().map(ShopDoc::of).collect(Collectors.toList());
        shopDocRepository.saveAll(docs);
        log.info("Full sync completed: {} shops indexed", docs.size());
        return Result.ok(docs.size());
    }

    @Override
    public void indexShop(Shop shop) {
        try {
            shopDocRepository.save(ShopDoc.of(shop));
        } catch (Exception e) {
            log.error("Failed to index shop id={}", shop.getId(), e);
        }
    }

    @Override
    public void deleteIndex(Long shopId) {
        try {
            shopDocRepository.deleteById(shopId);
        } catch (Exception e) {
            log.error("Failed to delete shop index id={}", shopId, e);
        }
    }

    // ═══════════════════════ 工具 ═══════════════════════

    private boolean isNotBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }
}
