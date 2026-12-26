package com.blog.search.service;

import com.blog.contract.event.ArticleEvent;

/** 索引维护（写路径）：由 MQ 消费与全量重建触发。 */
public interface ArticleIndexService {

    /**
     * 按文章权威状态同步索引（覆盖 PUBLISHED/UPDATED/DELETED/TAKEDOWN 全部事件类型）：
     * 权威回查 article-service，已发布则版本校验后写入权威文档，不存在或非 PUBLISHED 则删索引；
     * 权威回查失败抛出异常交由 MQ 重试与死信队列处理。
     */
    void syncFromEvent(ArticleEvent event);

    /** 兼容入口：等价于 {@link #syncFromEvent(ArticleEvent)}。 */
    void index(ArticleEvent event);

    /** 按文章 id 删除索引。 */
    void delete(Long articleId);

    /** 全量重建：Feign 分页拉取 article-service 已发布文章 → 清空索引 → 写入；返回重建条数。 */
    int reindex();
}
