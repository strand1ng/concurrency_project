package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.entity.KafkaOutboxMessage;
import com.hmdp.entity.dto.FeishuAlertDTO;
import com.hmdp.service.IKafkaOutboxService;
import com.hmdp.utils.kafka.FeishuAlertNotifier;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.List;

@RestController
@RequestMapping("/kafka/outbox")
public class KafkaOutboxController {

    @Resource
    private IKafkaOutboxService kafkaOutboxService;
    @Resource
    private FeishuAlertNotifier feishuAlertNotifier;

    @GetMapping("/business/{businessId}")
    public Result getByBusinessId(@PathVariable("businessId") String businessId) {
        KafkaOutboxMessage message = kafkaOutboxService.getLatestByBusinessId(businessId);
        return Result.ok(message);
    }

    @GetMapping("/latest")
    public Result latest(@RequestParam(value = "limit", defaultValue = "20") Integer limit) {
        List<KafkaOutboxMessage> messages = kafkaOutboxService.listLatest(limit);
        return Result.ok(messages);
    }

    @PostMapping("/alert/test")
    public Result sendFeishuTestAlert(@RequestBody FeishuAlertDTO dto) {
        String title = dto.getTitle() == null ? "Kafka DLQ Alert Test" : dto.getTitle();
        String content = dto.getContent() == null ? "Manual Feishu webhook verification from /kafka/outbox/alert/test" : dto.getContent();
        boolean sent = feishuAlertNotifier.notifyDlq(title, content);
        return sent ? Result.ok("Feishu alert sent") : Result.fail("Feishu alert failed");
    }
}
