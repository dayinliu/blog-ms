package com.blog.article.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.article.dto.ArticleAuthorAggregateRow;
import com.blog.article.dto.ArticleStatusStatsRow;
import com.blog.article.entity.Article;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 文章 Mapper（契约 v2.0）。
 *
 * <p>分页用自定义 LIMIT/OFFSET + COUNT SQL（未启用 PaginationInnerInterceptor，
 * 原因见 MybatisPlusConfig）；自定义 SQL 中手动过滤 deleted=0（@TableLogic 仅作用于包装器查询）。</p>
 */
public interface ArticleMapper extends BaseMapper<Article> {

    /**
     * 公开列表：仅 PUBLISHED 未删除；置顶优先；
     * sort=latest：COALESCE(published_at, created_at) DESC；sort=hot：确定性热度分 DESC（ARCHITECTURE-V2 §4.1）。
     * keyword 对 title/summary LIKE；tag 走 article_tag_rel join；categoryId/authorId 过滤。
     */
    @Select("""
            <script>
            SELECT a.* FROM article a
            <if test="tag != null and tag != ''">
              JOIN article_tag_rel r ON r.article_id = a.id
              JOIN article_tag t ON t.id = r.tag_id AND t.name = #{tag}
            </if>
            WHERE a.status = 'PUBLISHED' AND a.deleted = 0
            <if test="categoryId != null"> AND a.category_id = #{categoryId}</if>
            <if test="authorId != null"> AND a.author_id = #{authorId}</if>
            <if test="keyword != null and keyword != ''">
              AND (a.title LIKE CONCAT('%', #{keyword}, '%') OR a.summary LIKE CONCAT('%', #{keyword}, '%'))
            </if>
            ORDER BY a.top DESC,
            <choose>
              <when test="sort == 'hot'">
                (a.view_count * 1.0 + a.like_count * 5.0 + a.favorite_count * 8.0 + a.comment_count * 6.0 + 1.0)
                / POW(GREATEST(TIMESTAMPDIFF(HOUR, COALESCE(a.published_at, a.created_at), NOW()), 0) + 2, 1.2) DESC,
              </when>
              <otherwise>
                COALESCE(a.published_at, a.created_at) DESC,
              </otherwise>
            </choose>
            a.id DESC
            LIMIT #{offset}, #{size}
            </script>
            """)
    List<Article> selectPublicList(@Param("offset") long offset,
                                   @Param("size") int size,
                                   @Param("categoryId") Long categoryId,
                                   @Param("tag") String tag,
                                   @Param("keyword") String keyword,
                                   @Param("authorId") Long authorId,
                                   @Param("sort") String sort);

    @Select("""
            <script>
            SELECT COUNT(*) FROM article a
            <if test="tag != null and tag != ''">
              JOIN article_tag_rel r ON r.article_id = a.id
              JOIN article_tag t ON t.id = r.tag_id AND t.name = #{tag}
            </if>
            WHERE a.status = 'PUBLISHED' AND a.deleted = 0
            <if test="categoryId != null"> AND a.category_id = #{categoryId}</if>
            <if test="authorId != null"> AND a.author_id = #{authorId}</if>
            <if test="keyword != null and keyword != ''">
              AND (a.title LIKE CONCAT('%', #{keyword}, '%') OR a.summary LIKE CONCAT('%', #{keyword}, '%'))
            </if>
            </script>
            """)
    long countPublicList(@Param("categoryId") Long categoryId,
                         @Param("tag") String tag,
                         @Param("keyword") String keyword,
                         @Param("authorId") Long authorId);

    /** 管理端全状态分页列表：?status&reviewStatus 精确匹配、keyword 对 title/summary LIKE、authorId 过滤。 */
    @Select("""
            <script>
            SELECT * FROM article
            WHERE deleted = 0
            <if test="status != null and status != ''"> AND status = #{status}</if>
            <if test="reviewStatus != null and reviewStatus != ''"> AND review_status = #{reviewStatus}</if>
            <if test="authorId != null"> AND author_id = #{authorId}</if>
            <if test="keyword != null and keyword != ''">
              AND (title LIKE CONCAT('%', #{keyword}, '%') OR summary LIKE CONCAT('%', #{keyword}, '%'))
            </if>
            ORDER BY created_at DESC, id DESC
            LIMIT #{offset}, #{size}
            </script>
            """)
    List<Article> selectAdminList(@Param("offset") long offset,
                                  @Param("size") int size,
                                  @Param("status") String status,
                                  @Param("reviewStatus") String reviewStatus,
                                  @Param("authorId") Long authorId,
                                  @Param("keyword") String keyword);

    @Select("""
            <script>
            SELECT COUNT(*) FROM article
            WHERE deleted = 0
            <if test="status != null and status != ''"> AND status = #{status}</if>
            <if test="reviewStatus != null and reviewStatus != ''"> AND review_status = #{reviewStatus}</if>
            <if test="authorId != null"> AND author_id = #{authorId}</if>
            <if test="keyword != null and keyword != ''">
              AND (title LIKE CONCAT('%', #{keyword}, '%') OR summary LIKE CONCAT('%', #{keyword}, '%'))
            </if>
            </script>
            """)
    long countAdminList(@Param("status") String status,
                        @Param("reviewStatus") String reviewStatus,
                        @Param("authorId") Long authorId,
                        @Param("keyword") String keyword);

    /** 创作者中心「我的文章」：指定作者全状态分页，?status 可选、keyword 对 title/summary LIKE。 */
    @Select("""
            <script>
            SELECT * FROM article
            WHERE deleted = 0 AND author_id = #{authorId}
            <if test="status != null and status != ''"> AND status = #{status}</if>
            <if test="keyword != null and keyword != ''">
              AND (title LIKE CONCAT('%', #{keyword}, '%') OR summary LIKE CONCAT('%', #{keyword}, '%'))
            </if>
            ORDER BY updated_at DESC, id DESC
            LIMIT #{offset}, #{size}
            </script>
            """)
    List<Article> selectMyList(@Param("offset") long offset,
                               @Param("size") int size,
                               @Param("authorId") long authorId,
                               @Param("status") String status,
                               @Param("keyword") String keyword);

    @Select("""
            <script>
            SELECT COUNT(*) FROM article
            WHERE deleted = 0 AND author_id = #{authorId}
            <if test="status != null and status != ''"> AND status = #{status}</if>
            <if test="keyword != null and keyword != ''">
              AND (title LIKE CONCAT('%', #{keyword}, '%') OR summary LIKE CONCAT('%', #{keyword}, '%'))
            </if>
            </script>
            """)
    long countMyList(@Param("authorId") long authorId,
                     @Param("status") String status,
                     @Param("keyword") String keyword);

    /** 关注动态：作者 ID 列表内的已发布文章，发布时间倒序（作者 ID 列表来自 interaction-service）。 */
    @Select("""
            <script>
            SELECT * FROM article
            WHERE status = 'PUBLISHED' AND deleted = 0
            AND author_id IN
            <foreach collection="authorIds" item="aid" open="(" separator="," close=")">#{aid}</foreach>
            ORDER BY COALESCE(published_at, created_at) DESC, id DESC
            LIMIT #{offset}, #{size}
            </script>
            """)
    List<Article> selectFollowingList(@Param("offset") long offset,
                                      @Param("size") int size,
                                      @Param("authorIds") List<Long> authorIds);

    @Select("""
            <script>
            SELECT COUNT(*) FROM article
            WHERE status = 'PUBLISHED' AND deleted = 0
            AND author_id IN
            <foreach collection="authorIds" item="aid" open="(" separator="," close=")">#{aid}</foreach>
            </script>
            """)
    long countFollowingList(@Param("authorIds") List<Long> authorIds);

    /** 批量按 ID 查询已发布文章（收藏列表回填），保持入参顺序无关、按 id 倒序。 */
    @Select("""
            <script>
            SELECT * FROM article
            WHERE status = 'PUBLISHED' AND deleted = 0
            AND id IN
            <foreach collection="ids" item="aid" open="(" separator="," close=")">#{aid}</foreach>
            ORDER BY id DESC
            </script>
            """)
    List<Article> selectPublishedByIds(@Param("ids") List<Long> ids);

    /**
     * 热门作者聚合（ARCHITECTURE-V2 §4.2）：在 article_db 单表聚合已发布文章作者，
     * 按 total_likes * 5 + total_views * 0.2 + article_count * 10 DESC 取前 N 位。
     */
    @Select("""
            SELECT author_id,
                   COUNT(*) AS article_count,
                   COALESCE(SUM(view_count), 0) AS total_views,
                   COALESCE(SUM(like_count), 0) AS total_likes,
                   COALESCE(SUM(favorite_count), 0) AS total_favorites,
                   COALESCE(SUM(comment_count), 0) AS total_comments
            FROM article
            WHERE status = 'PUBLISHED' AND deleted = 0
            GROUP BY author_id
            ORDER BY (COALESCE(SUM(like_count), 0) * 5 + COALESCE(SUM(view_count), 0) * 0.2 + COUNT(*) * 10) DESC,
                     author_id ASC
            LIMIT #{limit}
            """)
    List<ArticleAuthorAggregateRow> selectHotAuthorAggregates(@Param("limit") int limit);

    /** 指定作者的已发布文章聚合（internal 作者统计）。 */
    @Select("""
            SELECT author_id,
                   COUNT(*) AS article_count,
                   COALESCE(SUM(view_count), 0) AS total_views,
                   COALESCE(SUM(like_count), 0) AS total_likes,
                   COALESCE(SUM(favorite_count), 0) AS total_favorites,
                   COALESCE(SUM(comment_count), 0) AS total_comments
            FROM article
            WHERE author_id = #{authorId} AND status = 'PUBLISHED' AND deleted = 0
            GROUP BY author_id
            """)
    ArticleAuthorAggregateRow selectAuthorPublishedStats(@Param("authorId") long authorId);

    /** 指定作者全状态聚合（创作者中心统计：总文章/各状态数/总阅读/总获赞/总收藏/总评论）。 */
    @Select("""
            SELECT author_id,
                   COUNT(*) AS article_count,
                   COALESCE(SUM(status = 'PUBLISHED'), 0) AS published_count,
                   COALESCE(SUM(status = 'DRAFT'), 0) AS draft_count,
                   COALESCE(SUM(status = 'OFFLINE'), 0) AS offline_count,
                   COALESCE(SUM(status = 'TAKEDOWN'), 0) AS takedown_count,
                   COALESCE(SUM(status = 'PENDING_REVIEW'), 0) AS pending_review_count,
                   COALESCE(SUM(view_count), 0) AS total_views,
                   COALESCE(SUM(like_count), 0) AS total_likes,
                   COALESCE(SUM(favorite_count), 0) AS total_favorites,
                   COALESCE(SUM(comment_count), 0) AS total_comments
            FROM article
            WHERE author_id = #{authorId} AND deleted = 0
            GROUP BY author_id
            """)
    ArticleAuthorAggregateRow selectAuthorAllStats(@Param("authorId") long authorId);

    /** 平台文章运营统计（internal，admin 看板）。 */
    @Select("""
            SELECT COUNT(*) AS article_total,
                   COALESCE(SUM(status = 'PUBLISHED'), 0) AS published_total,
                   COALESCE(SUM(status = 'DRAFT'), 0) AS draft_total,
                   COALESCE(SUM(status = 'OFFLINE'), 0) AS offline_total,
                   COALESCE(SUM(status = 'TAKEDOWN'), 0) AS takedown_total,
                   COALESCE(SUM(status = 'PENDING_REVIEW'), 0) AS pending_review_total,
                   COALESCE(SUM(review_status = 'UNREVIEWED'), 0) AS unreviewed_total,
                   COALESCE(SUM(view_count), 0) AS total_views
            FROM article
            WHERE deleted = 0
            """)
    ArticleStatusStatsRow selectStatusStats();

    /** internal：PUBLISHED 全量分页（按 id 升序，便于 search-service 逐页稳定重建索引）。 */
    @Select("SELECT * FROM article WHERE status = 'PUBLISHED' AND deleted = 0 ORDER BY id ASC LIMIT #{offset}, #{size}")
    List<Article> selectPublishedForIndex(@Param("offset") long offset, @Param("size") int size);

    @Select("SELECT COUNT(*) FROM article WHERE status = 'PUBLISHED' AND deleted = 0")
    long countPublishedForIndex();

    /** 归档：PUBLISHED 的 id/title/created_at，时间倒序（Java 侧按年/月分组）。 */
    @Select("SELECT id, title, created_at FROM article WHERE status = 'PUBLISHED' AND deleted = 0 ORDER BY created_at DESC, id DESC")
    List<Article> selectArchives();

    /** 浏览量回写：取库内值与 Redis 值的较大者（UPDATE ... SET view_count=GREATEST(view_count, redis值)）。 */
    @Update("UPDATE article SET view_count = GREATEST(view_count, #{viewCount}) WHERE id = #{id} AND deleted = 0")
    int updateViewCountGreatest(@Param("id") Long id, @Param("viewCount") long viewCount);

    /** 点赞数同步（B2：数据库单条条件更新，仅当事件版本严格大于已落库版本时覆盖，杜绝跨实例/重启/乱序倒退）。 */
    @Update("UPDATE article SET like_count = #{count}, like_count_ver = #{ver} WHERE id = #{id} AND deleted = 0 AND like_count_ver < #{ver}")
    int updateLikeCountIfNewer(@Param("id") Long id, @Param("count") long count, @Param("ver") long ver);

    /** 收藏数同步（B2：数据库单条条件更新，仅当事件版本严格大于已落库版本时覆盖）。 */
    @Update("UPDATE article SET favorite_count = #{count}, favorite_count_ver = #{ver} WHERE id = #{id} AND deleted = 0 AND favorite_count_ver < #{ver}")
    int updateFavoriteCountIfNewer(@Param("id") Long id, @Param("count") long count, @Param("ver") long ver);

    /** 已展示评论数同步（B2：数据库单条条件更新，仅当事件版本严格大于已落库版本时覆盖）。 */
    @Update("UPDATE article SET comment_count = #{count}, comment_count_ver = #{ver} WHERE id = #{id} AND deleted = 0 AND comment_count_ver < #{ver}")
    int updateCommentCountIfNewer(@Param("id") Long id, @Param("count") long count, @Param("ver") long ver);

    /** 兼容旧调用的点赞/收藏/评论计数直写。 */
    @Update("UPDATE article SET like_count = #{count} WHERE id = #{id} AND deleted = 0")
    int updateLikeCount(@Param("id") Long id, @Param("count") long count);

    @Update("UPDATE article SET favorite_count = #{count} WHERE id = #{id} AND deleted = 0")
    int updateFavoriteCount(@Param("id") Long id, @Param("count") long count);

    @Update("UPDATE article SET comment_count = #{count} WHERE id = #{id} AND deleted = 0")
    int updateCommentCount(@Param("id") Long id, @Param("count") long count);
}
