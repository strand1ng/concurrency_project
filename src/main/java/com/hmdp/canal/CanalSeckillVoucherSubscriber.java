package com.hmdp.canal;

import com.alibaba.otter.canal.client.CanalConnector;
import com.alibaba.otter.canal.client.CanalConnectors;
import com.alibaba.otter.canal.protocol.CanalEntry;
import com.alibaba.otter.canal.protocol.Message;
import com.hmdp.config.CanalProperties;
import com.hmdp.service.SeckillVoucherRedisSyncService;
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
public class CanalSeckillVoucherSubscriber {

    private final CanalProperties canalProperties;
    private final SeckillVoucherRedisSyncService seckillVoucherRedisSyncService;

    private final ExecutorService executorService = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "canal-seckill-voucher-subscriber");
        thread.setDaemon(true);
        return thread;
    });

    private volatile boolean running;

    @javax.annotation.PostConstruct
    public void start() {
        running = true;
        executorService.submit(this::consumeLoop);
        log.info("Canal seckill voucher subscriber started, destination={}, filter={}",
                canalProperties.getDestination(), canalProperties.getFilter());
    }

    @PreDestroy
    public void stop() {
        running = false;
        executorService.shutdownNow();
        log.info("Canal seckill voucher subscriber stopped");
    }

    private void consumeLoop() {
        while (running) {
            CanalConnector connector = null;
            long batchId = -1L;
            try {
                connector = newConnector();
                connector.connect();
                connector.subscribe(canalProperties.getFilter());
                connector.rollback();
                log.info("Canal connected, destination={}, filter={}",
                        canalProperties.getDestination(), canalProperties.getFilter());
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
                log.error("Canal consume loop failed, destination={}, batchId={}",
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
                        log.warn("Canal disconnect failed", e);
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
            if (!"tb_seckill_voucher".equals(entry.getHeader().getTableName())) {
                continue;
            }
            for (CanalEntry.RowData rowData : rowChange.getRowDatasList()) {
                Long voucherId = null;
                Integer stock = null;
                for (CanalEntry.Column column : rowData.getAfterColumnsList()) {
                    if ("voucher_id".equals(column.getName())) {
                        voucherId = parseLong(column.getValue());
                    } else if ("stock".equals(column.getName())) {
                        stock = parseInteger(column.getValue());
                    }
                }
                if (voucherId == null || stock == null) {
                    log.warn("Skip canal seckill voucher insert because required columns are missing, table={}, rowData={}",
                            entry.getHeader().getTableName(), rowData);
                    continue;
                }
                log.info("Canal detected new seckill voucher insert, voucherId={}, stock={}, schema={}, table={}",
                        voucherId, stock, entry.getHeader().getSchemaName(), entry.getHeader().getTableName());
                seckillVoucherRedisSyncService.syncStockToRedis(voucherId, stock, "canal");
            }
        }
    }

    private Long parseLong(String value) {
        return value == null || value.isEmpty() ? null : Long.valueOf(value);
    }

    private Integer parseInteger(String value) {
        return value == null || value.isEmpty() ? null : Integer.valueOf(value);
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
