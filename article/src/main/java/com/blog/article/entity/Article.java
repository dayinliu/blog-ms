package com.blog.article.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Data;

import java.time.LocalDateTime;

/** 文章（article 表，契约 v2.0）：含 author_name 冗余、top 置顶、互动计数、审核/违规下架字段、version 乐观锁、deleted 逻辑删除。 */
@Data
@TableName("article")
public class Article {

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_PUBLISHED = "PUBLISHED";
    public static final String STATUS_OFFLINE = "OFFLINE";
    public static final String STATUS_TAKEDOWN = "TAKEDOWN";
    public static final String STATUS_PENDING_REVIEW = "PENDING_REVIEW";

    public static final String REVIEW_UNREVIEWED = "UNREVIEWED";
    public static final String REVIEW_APPROVED = "APPROVED";
    public static final String REVIEW_REJECTED = "REJECTED";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String title;

    private String summary;

    private String content;

    private String coverUrl;

    private Long authorId;

    /** 作者名冗余列：写入时从身份头（UserContext）取，读取不再回查用户服务。 */
    private String authorName;

    private Long categoryId;

    /** DRAFT / PUBLISHED / OFFLINE / TAKEDOWN / PENDING_REVIEW */
    private String status;

    /** UNREVIEWED / APPROVED / REJECTED */
    private String reviewStatus;

    /** 管理员违规下架原因（TAKEDOWN 时有值） */
    private String takedownReason;

    private LocalDateTime takedownAt;

    /** 执行违规下架的管理员 ID */
    private Long takedownBy;

    /** 置顶：1 是 0 否（契约未提供设置接口，默认 0，见 README 遗留项） */
    private Integer top;

    private Long viewCount;

    /** 点赞数（由 article.stats.q 消费 interaction.* 事件按最新总数幂等覆盖） */
    private Long likeCount;

    /** 点赞数同步版本（数据库条件更新防乱序覆盖） */
    private Long likeCountVer;

    /** 收藏数（由 article.stats.q 消费 interaction.* 事件按最新总数幂等覆盖） */
    private Long favoriteCount;

    /** 收藏数同步版本（数据库条件更新防乱序覆盖） */
    private Long favoriteCountVer;

    /** 已展示（APPROVED）评论数（由 article.stats.q 消费 comment.* 事件按最新总数幂等覆盖） */
    private Long commentCount;

    /** 评论数同步版本（数据库条件更新防乱序覆盖） */
    private Long commentCountVer;

    /** 首次/最新发布时间 */
    private LocalDateTime publishedAt;

    /** 逻辑删除 */
    @TableLogic
    private Integer deleted;

    /** 乐观锁 */
    @Version
    private Integer version;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
