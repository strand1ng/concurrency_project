package com.hmdp.cache.hotkey;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

@Slf4j
@Configuration
public class HotKeyConfig {

    private final Set<String> promoted = ConcurrentHashMap.newKeySet();

    @Bean
    public HotKeyDetector hotKeyDetector() {
        HotKeyDetector detector = HotKeyDetector.builder()
            .windowSize(10, TimeUnit.SECONDS)
            .bucketCount(10)
            .hotThreshold(50)
            .cmsWidth(2000)
            .cmsDepth(4)
            .onHotKey(key -> {
                if (promoted.add(key)) {
                    log.info("[HotKey] DETECTED HOT: {} — would promote to L1 cache", key);
                }
            })
            .onCoolDown(key -> {
                if (promoted.remove(key)) {
                    log.info("[HotKey] Cooled down: {} — would evict from L1", key);
                }
            })
            .build();

        detector.start();
        log.info("HotKeyDetector bean created");
        return detector;
    }
}
