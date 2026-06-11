package com.hmdp.utils.kafka;

import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.Map;

@Component
@Slf4j
public class FeishuAlertNotifier {

    private final RestTemplate restTemplate = new RestTemplate();

    @Value("${app.kafka.alert.feishu-webhook:}")
    private String feishuWebhook;

    public boolean notifyDlq(String title, String content) {
        if (feishuWebhook == null || feishuWebhook.trim().isEmpty()) {
            log.warn("Feishu webhook not configured, skip alert. title={}, content={}", title, content);
            return false;
        }
        Map<String, Object> body = new HashMap<>();
        body.put("msg_type", "text");
        Map<String, Object> text = new HashMap<>();
        text.put("text", title + "\n" + content);
        body.put("content", text);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        try {
            log.info("Sending Feishu alert, title={}, content={}", title, content);
            ResponseEntity<String> response = restTemplate.postForEntity(feishuWebhook,
                    new HttpEntity<>(JSONUtil.toJsonStr(body), headers), String.class);
            log.info("Feishu alert sent, statusCode={}, responseBody={}", response.getStatusCodeValue(), response.getBody());
            return response.getStatusCode().is2xxSuccessful();
        } catch (Exception e) {
            log.error("Failed to send Feishu alert", e);
            return false;
        }
    }
}
