package com.hmdp.controller;

import com.hmdp.cache.hotkey.HotKeyDetector;
import com.hmdp.dto.Result;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/hotkey")
public class HotKeyController {

    @Resource
    private HotKeyDetector hotKeyDetector;

    @GetMapping("/status")
    public Result status(@RequestParam("key") String key) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("key", key);
        data.put("estimatedFrequency", hotKeyDetector.estimateFrequency(key));
        data.put("isHot", hotKeyDetector.isHot(key));
        data.put("threshold", hotKeyDetector.getHotThreshold());
        return Result.ok(data);
    }

    @GetMapping("/threshold")
    public Result threshold() {
        return Result.ok(hotKeyDetector.getHotThreshold());
    }
}
