package com.blog.article.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.article.entity.ArticleSyncOutbox;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/** 文章事件事务发件箱 Mapper。 */
public interface ArticleSyncOutboxMapper extends BaseMapper<ArticleSyncOutbox> {

    @Select("SELECT * FROM article_sync_outbox WHERE status = 'PENDING' AND next_retry_at <= #{now} ORDER BY id ASC LIMIT #{limit}")
    List<ArticleSyncOutbox> selectDuePending(@Param("now") LocalDateTime now, @Param("limit") int limit);
}
