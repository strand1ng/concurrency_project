package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.entity.BlogComments;
import com.hmdp.service.IBlogCommentsService;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;

@RestController
@RequestMapping("/blog-comments")
public class BlogCommentsController {

    @Resource
    private IBlogCommentsService blogCommentsService;

    @PostMapping("/{blogId}")
    public Result saveComment(@PathVariable Long blogId, @RequestBody BlogComments comment) {
        comment.setBlogId(blogId);
        return blogCommentsService.saveComment(comment);
    }

    @GetMapping("/{blogId}")
    public Result queryComments(@PathVariable Long blogId,
                                @RequestParam(defaultValue = "0") Integer offset,
                                @RequestParam(defaultValue = "10") Integer limit) {
        return blogCommentsService.queryCommentsByBlogId(blogId, offset, limit);
    }
}
