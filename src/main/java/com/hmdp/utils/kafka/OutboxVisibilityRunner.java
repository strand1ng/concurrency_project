package com.hmdp.utils.kafka;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class OutboxVisibilityRunner implements ApplicationRunner {

    @Override
    public void run(ApplicationArguments args) {
        log.info("Kafka outbox visibility enabled. Query latest outbox rows via GET /kafka/outbox/latest");
        log.info("Query a specific business flow via GET /kafka/outbox/business/{businessId}");
    }
}
