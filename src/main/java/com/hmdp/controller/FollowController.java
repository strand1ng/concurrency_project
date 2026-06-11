package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.service.IFollowService;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;

@RestController
@RequestMapping("/follow")
public class FollowController {
    @Resource
    private IFollowService followService;

    @PutMapping("/{id}/{isFollow}")
    public Result follow(@PathVariable("id") Long followUserId,
                         @PathVariable("isFollow") Boolean isFollow) {
        return followService.follow(followUserId, isFollow);
    }

    @GetMapping("/or/not/{id}")
    public Result isFollow(@PathVariable("id") Long followUserId) {
        return followService.isFollow(followUserId);
    }

    /**
     * 共同关注列表（原有接口，Redis Set SINTER 实现）。
     */
    @GetMapping("/common/{id}")
    public Result followCommons(@PathVariable("id") Long id) {
        return followService.followCommons(id);
    }

    /**
     * Layer 1: 共同关注数量（实时 Bitmap AND + Cardinality，不缓存）。
     */
    @GetMapping("/mutual/count/{targetUserId}")
    public Result mutualFollowCount(@PathVariable Long targetUserId) {
        return followService.mutualFollowCount(targetUserId);
    }

    /**
     * Layer 2+3: 共同关注用户列表（按需缓存，热点用户长 TTL）。
     */
    @GetMapping("/mutual/list/{targetUserId}")
    public Result mutualFollowList(@PathVariable Long targetUserId,
                                   @RequestParam(defaultValue = "1") Integer page,
                                   @RequestParam(defaultValue = "20") Integer pageSize) {
        return followService.mutualFollowList(targetUserId, page, pageSize);
    }
}
