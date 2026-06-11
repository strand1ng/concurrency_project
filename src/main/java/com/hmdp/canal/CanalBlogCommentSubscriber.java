package com.hmdp.canal;

import com.alibaba.otter.canal.client.CanalConnector;
import com.alibaba.otter.canal.client.CanalConnectors;
import com.alibaba.otter.canal.protocol.CanalEntry;
import com.alibaba.otter.canal.protocol.Message;
import com.hmdp.config.CanalProperties;
import com.hmdp.service.BlogCommentRedisSyncService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Component
@ConditionalOnProperty(prefix = "app.canal", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class CanalBlogCommentSubscriber {

    private final CanalProperties canalProperties;
    private final BlogCommentRedisSyncService blogCommentRedisSyncService;

    private final ExecutorService executorService = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "canal-blog-comment-subscriber");
        thread.setDaemon(true);
        return thread;
    });

    private volatile boolean running;

    @javax.annotation.PostConstruct
    public void start() {
        running = true;
        executorService.submit(this::consumeLoop);
        log.info("Canal blog comment subscriber started, destination={}, filter={}",
                canalProperties.getDestination(), canalProperties.getBlogCommentFilter());
    }

    @PreDestroy
    public void stop() {
        running = false;
        executorService.shutdownNow();
        log.info("Canal blog comment subscriber stopped");
    }

    private void consumeLoop() {
        while (running) {
            CanalConnector connector = null;
            long batchId = -1L;
            try {
                connector = newConnector();
                connector.connect();
                connector.subscribe(canalProperties.getBlogCommentFilter());
                connector.rollback();
                log.info("Canal blog comment subscriber connected, destination={}, filter={}",
                        canalProperties.getDestination(), canalProperties.getBlogCommentFilter());
                while (running) {
                    Message message = connector.getWithoutAck(canalProperties.getBatchSize());
                    batchId = message.getId();
                    List<CanalEntry.Entry> entries = message.getEntries();
                    if (batchId == -1 || entries == null || entries.isEmpty()) {
                        sleep(canalProperties.getIdleSleepMs());
                        continue;
                    }
                    processEntries(entries);
                    connector.ack(batchId);
                    batchId = -1L;
                }
            } catch (Exception e) {
                log.error("Canal blog comment consume loop failed, destination={}, batchId={}",
                        canalProperties.getDestination(), batchId, e);
                if (connector != null && batchId > 0) {
                    try {
                        connector.rollback(batchId);
                    } catch (Exception rollbackException) {
                        log.error("Canal rollback failed, batchId={}", batchId, rollbackException);
                    }
                }
                sleep(canalProperties.getReconnectSleepMs());
            } finally {
                if (connector != null) {
                    try {
                        connector.disconnect();
                    } catch (Exception e) {
                        log.warn("Canal blog comment subscriber disconnect failed", e);
                    }
                }
            }
        }
    }

    private CanalConnector newConnector() {
        return CanalConnectors.newSingleConnector(
                new InetSocketAddress(canalProperties.getHost(), canalProperties.getPort()),
                canalProperties.getDestination(),
                canalProperties.getUsername(),
                canalProperties.getPassword());
    }

    private void processEntries(List<CanalEntry.Entry> entries) throws Exception {
        for (CanalEntry.Entry entry : entries) {
            if (entry.getEntryType() != CanalEntry.EntryType.ROWDATA) {
                continue;
            }
            CanalEntry.RowChange rowChange = CanalEntry.RowChange.parseFrom(entry.getStoreValue());
            if (rowChange.getEventType() != CanalEntry.EventType.INSERT) {
                continue;
            }
            if (!"tb_blog_comments".equals(entry.getHeader().getTableName())) {
                continue;
            }
            for (CanalEntry.RowData rowData : rowChange.getRowDatasList()) {
                Long id = null;
                Long userId = null;
                Long blogId = null;
                Long parentId = null;
                Long answerId = null;
                String content = null;
                Integer liked = 0;
                Integer status = 0;
                Long createTimeMillis = null;

                for (CanalEntry.Column column : rowData.getAfterColumnsList()) {
                    switch (column.getName()) {
                        case "id":
                            id = parseLong(column.getValue());
                            break;
                        case "user_id":
                            userId = parseLong(column.getValue());
                            break;
                        case "blog_id":
                            blogId = parseLong(column.getValue());
                            break;
                        case "parent_id":
                            parentId = parseLong(column.getValue());
                            break;
                        case "answer_id":
                            answerId = parseLong(column.getValue());
                            break;
                        case "content":
                            content = column.getValue();
                            break;
                        case "liked":
                            liked = parseInteger(column.getValue());
                            break;
                        case "status":
                            status = parseInteger(column.getValue());
                            break;
                        case "create_time":
                            createTimeMillis = parseTimestamp(column.getValue());
                            break;
                    }
                }
                if (id == null || userId == null || blogId == null || content == null || createTimeMillis == null) {
                    log.warn("Skip canal blog comment insert because required columns are missing, table={}",
                            entry.getHeader().getTableName());
                    continue;
                }
                log.info("Canal detected new blog comment insert, commentId={}, blogId={}, userId={}",
                        id, blogId, userId);
                blogCommentRedisSyncService.syncCommentToRedis(
                        id, userId, blogId, parentId != null ? parentId : 0L,
                        answerId != null ? answerId : 0L, content,
                        liked != null ? liked : 0, status != null ? status : 0,
                        createTimeMillis);
            }
        }
    }

    private Long parseLong(String value) {
        return value == null || value.isEmpty() ? null : Long.valueOf(value);
    }

    private Integer parseInteger(String value) {
        return value == null || value.isEmpty() ? null : Integer.valueOf(value);
    }

    private Long parseTimestamp(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            java.time.LocalDateTime ldt = java.time.LocalDateTime.parse(value, java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            return ldt.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        } catch (Exception e) {
            log.warn("Failed to parse timestamp: {}", value, e);
            return System.currentTimeMillis();
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
