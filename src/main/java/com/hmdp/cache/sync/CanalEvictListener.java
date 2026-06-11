package com.hmdp.cache.sync;

import com.alibaba.otter.canal.client.CanalConnector;
import com.alibaba.otter.canal.client.CanalConnectors;
import com.alibaba.otter.canal.protocol.CanalEntry;
import com.alibaba.otter.canal.protocol.Message;
import com.hmdp.cache.CacheService;
import com.hmdp.config.CanalProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.net.InetSocketAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Canal binlog 监听器 —— 自动缓存淘汰。
 *
 * 使用独立的 filter 配置（app.canal.cache-evict-filter），与 seckill-voucher 和
 * blog-comment 的 Canal 订阅互不干扰。
 *
 * 表名 → 缓存 key 映射采用约定优于配置：
 *   tb_shop → cache:shop:
 *   tb_blog → cache:blog:
 * 即：去掉 "tb_" 前缀，前面加 "cache:"，后面加 ":"。
 *
 * 一致性级别：最终一致 (eventual consistency)
 * 延迟窗口：Canal 处理延迟 ~50-200ms
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.canal", name = "enabled", havingValue = "true")
public class CanalEvictListener {

    private final CanalProperties canalProperties;
    private final StringRedisTemplate stringRedisTemplate;
    private final CacheService cacheService;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "canal-cache-evict");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean running;

    private static final String EVICT_CHANNEL = "cache:evict";

    /**
     * Parsed at startup from cache-evict-filter so we know which tables
     * produce which cache key prefixes.
     */
    private final Map<String, String> tableToKeyPrefix = new HashMap<>();

    public CanalEvictListener(CanalProperties canalProperties,
                              StringRedisTemplate stringRedisTemplate,
                              CacheService cacheService) {
        this.canalProperties = canalProperties;
        this.stringRedisTemplate = stringRedisTemplate;
        this.cacheService = cacheService;
    }

    @PostConstruct
    public void start() {
        String filter = canalProperties.getCacheEvictFilter();
        buildTableMapping(filter);
        running = true;
        executor.submit(() -> consumeLoop(filter));
        log.info("CanalEvictListener started, filter={}, tables={}", filter, tableToKeyPrefix.keySet());
    }

    @PreDestroy
    public void stop() {
        running = false;
        executor.shutdownNow();
        log.info("CanalEvictListener stopped");
    }

    /**
     * Parse the filter string (e.g. "hmdp.tb_shop,hmdp.tb_blog")
     * and build the table → key-prefix mapping by convention.
     */
    private void buildTableMapping(String filter) {
        if (filter == null || filter.isEmpty()) return;
        for (String entry : filter.split(",")) {
            String trimmed = entry.trim();
            int dot = trimmed.indexOf('.');
            String tableName = dot >= 0 ? trimmed.substring(dot + 1) : trimmed;
            if (tableName.startsWith("tb_")) {
                String entity = tableName.substring(3);  // tb_shop → shop
                tableToKeyPrefix.put(tableName, "cache:" + entity + ":");
            }
        }
    }

    private void consumeLoop(String filter) {
        CanalConnector connector = null;
        try {
            connector = CanalConnectors.newSingleConnector(
                    new InetSocketAddress(canalProperties.getHost(), canalProperties.getPort()),
                    canalProperties.getDestination(),
                    canalProperties.getUsername(),
                    canalProperties.getPassword());
            connector.connect();
            connector.subscribe(filter);
            connector.rollback();

            while (running && !Thread.currentThread().isInterrupted()) {
                try {
                    Message message = connector.getWithoutAck(canalProperties.getBatchSize());
                    if (message.getId() == -1L) {
                        Thread.sleep(canalProperties.getIdleSleepMs());
                        continue;
                    }
                    List<CanalEntry.Entry> entries = message.getEntries();
                    for (CanalEntry.Entry entry : entries) {
                        if (entry.getEntryType() != CanalEntry.EntryType.ROWDATA) continue;
                        processRowData(entry);
                    }
                    connector.ack(message.getId());
                } catch (Exception e) {
                    log.warn("Canal consume error, reconnecting...", e);
                    try { Thread.sleep(canalProperties.getReconnectSleepMs()); } catch (InterruptedException ie) { break; }
                    connector.disconnect();
                    connector.connect();
                    connector.subscribe(filter);
                }
            }
        } catch (Exception e) {
            log.error("CanalEvictListener failed", e);
        } finally {
            if (connector != null) connector.disconnect();
        }
    }

    private void processRowData(CanalEntry.Entry entry) throws Exception {
        CanalEntry.RowChange rowChange = CanalEntry.RowChange.parseFrom(entry.getStoreValue());
        CanalEntry.EventType eventType = rowChange.getEventType();
        if (eventType != CanalEntry.EventType.UPDATE && eventType != CanalEntry.EventType.DELETE) {
            return;
        }

        String tableName = entry.getHeader().getTableName();
        String keyPrefix = tableToKeyPrefix.get(tableName);
        if (keyPrefix == null) return;

        for (CanalEntry.RowData rowData : rowChange.getRowDatasList()) {
            String id = extractId(rowData, eventType);
            if (id == null) continue;

            String cacheKey = keyPrefix + id;

            // 1. 淘汰本节点
            cacheService.evict(cacheKey);

            // 2. Pub/Sub 广播跨节点 L1 淘汰
            try {
                stringRedisTemplate.convertAndSend(EVICT_CHANNEL, cacheKey);
            } catch (Exception ex) {
                log.warn("Failed to broadcast evict for key: {}", cacheKey, ex);
            }

            log.debug("Canal auto-evict: table={}, id={}, key={}", tableName, id, cacheKey);
        }
    }

    private String extractId(CanalEntry.RowData rowData, CanalEntry.EventType eventType) {
        List<CanalEntry.Column> columns = eventType == CanalEntry.EventType.DELETE
                ? rowData.getBeforeColumnsList()
                : rowData.getAfterColumnsList();
        for (CanalEntry.Column col : columns) {
            if ("id".equals(col.getName())) return col.getValue();
        }
        return null;
    }
}
