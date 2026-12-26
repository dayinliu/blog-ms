package com.blog.comment.service;

import com.blog.comment.dto.CommentCreateRequest;
import com.blog.comment.dto.CommentDTO;
import com.blog.common.core.PageResult;
import com.blog.contract.dto.CommentMetaDTO;
import com.blog.contract.dto.CommentNodeDTO;

import java.util.List;
import java.util.Map;

/** 评论服务（契约 v2.0）。 */
public interface CommentService {

    /** 发表评论 [AUTH]：默认 status=APPROVED 直显，发 comment.created（含最新 APPROVED 评论总数）。 */
    CommentDTO create(CommentCreateRequest request);

    /** 公开评论树：仅 APPROVED 且未删除，顶级按 page/size 分页，children 每层时间正序，含 @被回复人昵称。 */
    PageResult<CommentNodeDTO> tree(Long articleId, int page, int size);

    /** 删除（本人或 ADMIN），逻辑删除 + 发 comment.deleted（含最新 APPROVED 评论总数）。 */
    void delete(Long id);

    /** 管理端分页列表，status/keyword（内容模糊）可选筛选 [ADMIN]。 */
    PageResult<CommentNodeDTO> adminList(int page, int size, String status, String keyword);

    /** 审核通过/恢复展示 + 发 comment.approved [ADMIN]。 */
    void approve(Long id);

    /** 隐藏/驳回评论 + 发 comment.hidden [ADMIN]。 */
    void reject(Long id);

    /** 已审核评论数（仅 APPROVED）：key=articleId。 */
    Map<Long, Long> countByArticleIds(List<Long> articleIds);

    /** internal：单条评论元信息（供举报校验与管理端展示摘要），不存在 40401。 */
    CommentMetaDTO getMetaById(Long id);
}
