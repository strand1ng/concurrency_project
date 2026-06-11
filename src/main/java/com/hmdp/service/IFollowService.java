package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.dto.Result;
import com.hmdp.entity.Follow;

public interface IFollowService extends IService<Follow> {

    /**
     * 关注或者取关
     *
     * @param followUserId 关注用户id
     * @param isFollow     是否关注
     * @return {@link Result}
     */
    Result follow(Long followUserId, Boolean isFollow);

    /**
     * 是否关注
     *
     * @param followUserId 关注用户id
     * @return {@link Result}
     */
    Result isFollow(Long followUserId);

    /**
     * 共同关注列表
     *
     * @param id 目标用户id
     * @return {@link Result}
     */
    Result followCommons(Long id);

    /**
     * Layer 1: 共同关注数量（实时计算，不缓存）。
     *
     * @param targetUserId 目标用户id
     * @return 共同关注数量
     */
    Result mutualFollowCount(Long targetUserId);

    /**
     * Layer 2 + 3: 共同关注用户列表（按需缓存）。
     *
     * @param targetUserId 目标用户id
     * @param page         页码（从 1 开始）
     * @param pageSize     每页大小
     * @return 共同关注用户列表
     */
    Result mutualFollowList(Long targetUserId, Integer page, Integer pageSize);
}
