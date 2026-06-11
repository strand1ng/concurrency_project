package com.hmdp.service.impl;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Blog;
import com.hmdp.entity.BlogComments;
import com.hmdp.entity.User;
import com.hmdp.mapper.BlogCommentsMapper;
import com.hmdp.mapper.BlogMapper;
import com.hmdp.service.IBlogCommentsService;
import com.hmdp.service.IUserService;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static com.hmdp.utils.RedisConstants.BLOG_COMMENTS_KEY;

@Service
@Slf4j
public class BlogCommentsServiceImpl extends ServiceImpl<BlogCommentsMapper, BlogComments> implements IBlogCommentsService {

    @Resource
    private IUserService userService;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private BlogMapper blogMapper;

    @Override
    @Transactional
    public Result saveComment(BlogComments comment) {
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            return Result.fail("请先登录");
        }
        Long userId = user.getId();
        comment.setUserId(userId);
        comment.setCreateTime(LocalDateTime.now());
        comment.setUpdateTime(LocalDateTime.now());
        if (comment.getLiked() == null) {
            comment.setLiked(0);
        }
        if (comment.getParentId() == null) {
            comment.setParentId(0L);
        }
        if (comment.getAnswerId() == null) {
            comment.setAnswerId(0L);
        }
        if (comment.getStatus() == null) {
            comment.setStatus(false);
        }

        boolean saved = save(comment);
        if (!saved) {
            return Result.fail("评论失败");
        }

        // 更新博客评论数
        UpdateWrapper<Blog> updateWrapper = new UpdateWrapper<>();
        updateWrapper.setSql("comments = comments + 1").eq("id", comment.getBlogId());
        blogMapper.update(null, updateWrapper);

        log.info("Comment saved, id={}, blogId={}, userId={}", comment.getId(), comment.getBlogId(), userId);
        return Result.ok(comment.getId());
    }

    @Override
    public Result queryCommentsByBlogId(Long blogId, Integer offset, Integer limit) {
        if (offset == null) {
            offset = 0;
        }
        if (limit == null || limit <= 0) {
            limit = 10;
        }

        String key = BLOG_COMMENTS_KEY + blogId;
        // 尝试从 Redis ZSet 获取评论，按时间倒序
        Set<String> commentJsons = stringRedisTemplate.opsForZSet()
                .reverseRange(key, offset, offset + limit - 1);
        if (commentJsons != null && !commentJsons.isEmpty()) {
            List<BlogComments> comments = parseAndFillComments(commentJsons);
            // 反转以保持时间升序 (旧的在上，新的在下)
            Collections.reverse(comments);
            return Result.ok(comments);
        }

        // Redis 未命中，降级到 MySQL
        log.info("Redis miss for comments, falling back to MySQL, blogId={}", blogId);
        List<BlogComments> dbComments = lambdaQuery()
                .eq(BlogComments::getBlogId, blogId)
                .orderByAsc(BlogComments::getCreateTime)
                .last("LIMIT " + offset + ", " + limit)
                .list();
        if (dbComments != null && !dbComments.isEmpty()) {
            fillCommentUserInfo(dbComments);
        }
        return Result.ok(dbComments != null ? dbComments : Collections.emptyList());
    }

    private List<BlogComments> parseAndFillComments(Set<String> commentJsons) {
        List<BlogComments> comments = new ArrayList<>();
        Set<Long> userIds = new HashSet<>();

        for (String json : commentJsons) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = JSONUtil.toBean(json, Map.class);
            BlogComments comment = new BlogComments();
            comment.setId(Long.valueOf(map.get("id").toString()));
            comment.setUserId(Long.valueOf(map.get("userId").toString()));
            comment.setBlogId(Long.valueOf(map.get("blogId").toString()));
            comment.setParentId(Long.valueOf(map.get("parentId").toString()));
            comment.setAnswerId(Long.valueOf(map.get("answerId").toString()));
            comment.setContent((String) map.get("content"));
            comment.setLiked(map.get("liked") != null ? Integer.valueOf(map.get("liked").toString()) : 0);
            comment.setStatus(map.get("status") != null && (Integer.valueOf(map.get("status").toString()) != 0));
            Object createTimeObj = map.get("createTime");
            if (createTimeObj != null) {
                comment.setCreateTime(LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(Long.valueOf(createTimeObj.toString())),
                        java.time.ZoneId.systemDefault()));
            }
            comments.add(comment);
            userIds.add(comment.getUserId());
        }

        // 批量查用户信息并填充
        if (!userIds.isEmpty()) {
            fillUserInfoFromIds(comments, userIds);
        }

        return comments;
    }

    private void fillCommentUserInfo(List<BlogComments> comments) {
        if (comments.isEmpty()) {
            return;
        }
        Set<Long> userIds = comments.stream()
                .map(BlogComments::getUserId)
                .collect(Collectors.toSet());
        fillUserInfoFromIds(comments, userIds);
    }

    private void fillUserInfoFromIds(List<BlogComments> comments, Set<Long> userIds) {
        List<User> users = userService.listByIds(userIds);
        Map<Long, User> userMap = users.stream()
                .collect(Collectors.toMap(User::getId, u -> u));
        for (BlogComments comment : comments) {
            User user = userMap.get(comment.getUserId());
            if (user != null) {
                comment.setUserName(user.getNickName());
                comment.setUserIcon(user.getIcon());
            }
        }
    }
}
