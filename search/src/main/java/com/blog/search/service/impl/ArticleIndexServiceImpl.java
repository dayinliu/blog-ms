package com.blog.search.service.impl;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.event.ArticleEvent;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.search.entity.ArticleDocument;
import com.blog.search.service.ArticleIndexService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.IndexOperations;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 索引维护实现（B3 权威状态同步强一致版）：
 * <ul>
 *   <li>无论收到 PUBLISHED/UPDATED 还是 DELETED/TAKEDOWN，均先向 article-service 查询权威状态：
 *       <ul>
 *         <li>40401 或当前状态非 PUBLISHED（TAKEDOWN/OFFLINE/DRAFT/PENDING_REVIEW）→ 立即删索引；</li>
 *         <li>当前状态为 PUBLISHED → 校验 ES 既有文档 updatedAt 版本单调性后，写入权威文档（避免迟到 DELETED/TAKEDOWN 误删已恢复文章，也避免迟到 UPDATED 重新暴露违规文章）；</li>
 *         <li>权威查询异常或响应异常 → 严格抛出异常交由 RabbitMQ 指数重试并路由至 {@code search.dlq}，绝不降级写入旧事件。</li>
 *       </ul>
 *   </li>
 *   <li>P1-13：写入/删除/重建前先 {@link #ensureIndexExists()} 自动建索引（按 ArticleDocument 映射），
 *       全新 ES 空库 reindex 不再必败，删除对缺失索引幂等；启动阶段可选初始化（异常告警不阻断服务启动）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ArticleIndexServiceImpl implements ArticleIndexService, ApplicationRunner {

    /** 契约要求：全量重建分页拉取 size=50 */
    private static final int REINDEX_PAGE_SIZE = 50;
    private static final String STATUS_PUBLISHED = "PUBLISHED";

    private final ElasticsearchOperations elasticsearchOperations;
    private final ArticleInternalClient articleInternalClient;

    /** P1-13：启动阶段可选初始化索引；失败仅告警，不阻断服务启动（首次同步/重建时自动重试）。 */
    @Override
    public void run(ApplicationArguments args) {
        try {
            boolean created = ensureIndexExists();
            log.info("ES 索引启动检查完成: index={}, created={}", ArticleDocument.class.getSimpleName(), created);
        } catch (Exception e) {
            log.warn("ES 索引启动初始化失败（不阻断启动，写入/重建时会自动重试）: {}", e.getMessage());
        }
    }

    /**
     * P1-13：确保索引存在——缺失时按 {@link ArticleDocument} 注解映射创建
     * （避免动态 mapping 退化），返回是否本次新建。
     */
    boolean ensureIndexExists() {
        IndexOperations indexOps = elasticsearchOperations.indexOps(ArticleDocument.class);
        if (indexOps.exists()) {
            return false;
        }
        indexOps.createWithMapping();
        log.info("ES 索引缺失，已按 ArticleDocument 映射创建");
        return true;
    }

    @Override
    public void syncFromEvent(ArticleEvent event) {
        if (event == null || event.getId() == null) {
            return;
        }
        Long articleId = event.getId();
        Result<ArticleIndexDTO> authResp = requireAuthoritativeArticle(articleId);
        if (authResp.getCode() == ErrorCode.NOT_FOUND) {
            delete(articleId);
            log.info("权威状态为不存在（40401），已清理 ES 索引 id={} eventAction={}", articleId, event.getAction());
            return;
        }
        ArticleIndexDTO authoritative = authResp.getData();
        if (authoritative == null || !STATUS_PUBLISHED.equals(authoritative.getStatus())) {
            delete(articleId);
            log.info("文章当前权威状态非 PUBLISHED（{}），已清理 ES 索引 id={} eventAction={}",
                    authoritative == null ? "null" : authoritative.getStatus(), articleId, event.getAction());
            return;
        }

        // 版本单调守卫：若 ES 已有严格更新版本的文档，跳过覆盖
        ArticleDocument existing = elasticsearchOperations.get(String.valueOf(articleId), ArticleDocument.class);
        LocalDateTime authUpdatedAt = authoritative.getUpdatedAt() != null
                ? authoritative.getUpdatedAt() : event.getUpdatedAt();
        if (existing != null && existing.getUpdatedAt() != null && authUpdatedAt != null
                && authUpdatedAt.isBefore(existing.getUpdatedAt())) {
            log.info("跳过迟到旧版文章事件 id={} authUpdatedAt={} existingUpdatedAt={}",
                    articleId, authUpdatedAt, existing.getUpdatedAt());
            return;
        }

        // P1-13：写入前确保索引存在（全新 ES 首条同步不再因缺索引失败）
        ensureIndexExists();
        // 以权威 DTO 写入索引（避免陈旧事件内容覆盖最新正文或标题）
        ArticleDocument doc = ArticleDocument.from(authoritative);
        if (doc.getUpdatedAt() == null) {
            doc.setUpdatedAt(event.getUpdatedAt());
        }
        elasticsearchOperations.save(doc);
        log.info("索引已按权威状态同步写入: id={}, title={}, eventAction={}",
                doc.getId(), doc.getTitle(), event.getAction());
    }

    @Override
    public void index(ArticleEvent event) {
        syncFromEvent(event);
    }

    @Override
    public void delete(Long articleId) {
        // P1-13：索引不存在时幂等返回，避免 NoSuchIndexException 干扰 MQ 重试判定
        IndexOperations indexOps = elasticsearchOperations.indexOps(ArticleDocument.class);
        if (!indexOps.exists()) {
            log.info("ES 索引尚不存在，幂等跳过删除: id={}", articleId);
            return;
        }
        elasticsearchOperations.delete(String.valueOf(articleId), ArticleDocument.class);
        log.info("索引已删除: id={}", articleId);
    }

    @Override
    public int reindex() {
        // P1-13：先确保索引存在；本次新建的空索引无需再执行 matchAll 清空
        boolean created = ensureIndexExists();
        List<ArticleIndexDTO> all = new ArrayList<>();
        int page = 1;
        while (true) {
            Result<PageResult<ArticleIndexDTO>> resp = articleInternalClient.listPublished(page, REINDEX_PAGE_SIZE);
            if (resp == null || resp.getCode() != Result.OK || resp.getData() == null || resp.getData().getList() == null) {
                throw new BizException(ErrorCode.SERVER_ERROR, "拉取已发布文章失败，重建中止");
            }
            List<ArticleIndexDTO> list = resp.getData().getList();
            if (list.isEmpty()) {
                break;
            }
            all.addAll(list);
            if (all.size() >= resp.getData().getTotal()) {
                break;
            }
            page++;
        }
        if (!created) {
            elasticsearchOperations.delete(NativeQuery.builder()
                    .withQuery(q -> q.matchAll(m -> m))
                    .build(), ArticleDocument.class);
        }
        if (!all.isEmpty()) {
            elasticsearchOperations.save(all.stream().map(ArticleDocument::from).toList());
        }
        log.info("全量重建完成: {} 篇", all.size());
        return all.size();
    }

    /** 权威回查 article-service；下游故障或响应异常时严格抛出异常，触发 RabbitMQ 重试与死信队列兜底。 */
    private Result<ArticleIndexDTO> requireAuthoritativeArticle(Long id) {
        Result<ArticleIndexDTO> resp;
        try {
            resp = articleInternalClient.getById(id);
        } catch (Exception e) {
            throw new BizException(ErrorCode.SERVER_ERROR,
                    "权威查询 article-service 失败（触发 MQ 重试/DLQ）id=" + id + ": " + e.getMessage());
        }
        if (resp == null) {
            throw new BizException(ErrorCode.SERVER_ERROR, "article-service 返回空响应（触发 MQ 重试/DLQ）id=" + id);
        }
        if (resp.getCode() != Result.OK && resp.getCode() != ErrorCode.NOT_FOUND) {
            throw new BizException(ErrorCode.SERVER_ERROR,
                    "article-service 返回异常错误码 code=" + resp.getCode() + " id=" + id);
        }
        return resp;
    }
}
