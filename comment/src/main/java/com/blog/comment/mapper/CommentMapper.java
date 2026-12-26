package com.blog.comment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.comment.entity.Comment;

/** 评论 Mapper：通用 CRUD 走 BaseMapper（逻辑删除由 @TableLogic 生效）。 */
public interface CommentMapper extends BaseMapper<Comment> {
}
