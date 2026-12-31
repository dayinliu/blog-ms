package com.blog.search.service;

import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.event.ArticleEvent;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.search.entity.ArticleDocument;
import com.blog.search.service.impl.ArticleIndexServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.IndexOperations;
import org.springframework.data.elasticsearch.core.query.Query;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 纯 Mockito 单测（B3 强化版 + P1-13 索引自愈）：全事件权威回查、权威查询异常不降级写入、迟到事件防覆盖/防误删、缺索引自动建索引与幂等删除。 */
class ArticleIndexServiceTest {

    private ElasticsearchOperations elasticsearchOperations;
    private IndexOperations indexOperations;
    private ArticleInternalClient articleInternalClient;
    private ArticleIndexServiceImpl service;

    @BeforeEach
    void setUp() {
        elasticsearchOperations = mock(ElasticsearchOperations.class);
        indexOperations = mock(IndexOperations.class);
        articleInternalClient = mock(ArticleInternalClient.class);
        service = new ArticleIndexServiceImpl(elasticsearchOperations, articleInternalClient);
        // 默认索引已存在（存量行为回归），P1-13 缺索引场景在各用例内覆写
        when(elasticsearchOperations.indexOps(ArticleDocument.class)).thenReturn(indexOperations);
        when(indexOperations.exists()).thenReturn(true);
    }

    private ArticleEvent fullEvent() {
        ArticleEvent event = new ArticleEvent();
        event.setAction(ArticleEvent.Action.PUBLISHED);
        event.setId(42L);
        event.setTitle("Spring Boot 入门");
        event.setSummary("本文介绍 Spring Boot");
        event.setContent("Spring Boot 是一个 Java 框架");
        event.setCoverUrl("http://img.blog.com/42.png");
        event.setAuthorId(9L);
        event.setAuthorName("alice");
        event.setAuthorNickname("爱丽丝");
        event.setAuthorAvatar("http://img.blog.com/avatar/9.png");
        event.setCategoryId(7L);
        event.setCategoryName("后端");
        event.setTags(List.of("Java", "Spring"));
        event.setPublishedAt(LocalDateTime.of(2026, 12, 26, 9, 0, 0));
        event.setUpdatedAt(LocalDateTime.of(2024, 5, 1, 12, 0, 0));
        return event;
    }

    @Test
    void eventToDocument_mapping_isComplete() {
        ArticleDocument doc = ArticleDocument.from(fullEvent());

        assertAll("ArticleEvent → ArticleDocument 字段映射完整（含 v2.0 作者画像与发布时间）",
                () -> assertEquals("42", doc.getId()),
                () -> assertEquals("Spring Boot 入门", doc.getTitle()),
                () -> assertEquals("本文介绍 Spring Boot", doc.getSummary()),
                () -> assertEquals("Spring Boot 是一个 Java 框架", doc.getContent()),
                () -> assertEquals("http://img.blog.com/42.png", doc.getCoverUrl()),
                () -> assertEquals(9L, doc.getAuthorId()),
                () -> assertEquals("alice", doc.getAuthorName()),
                () -> assertEquals("爱丽丝", doc.getAuthorNickname()),
                () -> assertEquals("http://img.blog.com/avatar/9.png", doc.getAuthorAvatar()),
                () -> assertEquals(7L, doc.getCategoryId()),
                () -> assertEquals("后端", doc.getCategoryName()),
                () -> assertEquals(List.of("Java", "Spring"), doc.getTags()),
                () -> assertEquals(LocalDateTime.of(2026, 12, 26, 9, 0, 0), doc.getPublishedAt()),
                () -> assertEquals(LocalDateTime.of(2024, 5, 1, 12, 0, 0), doc.getUpdatedAt()));
    }

    @Test
    void eventDrivenDocument_defaultsInteractionCountsToZero() {
        ArticleDocument doc = ArticleDocument.from(fullEvent());
        assertEquals(0L, doc.getViewCount());
        assertEquals(0L, doc.getLikeCount());
    }

    @Test
    void indexDtoToDocument_mapping_isComplete() {
        ArticleDocument doc = ArticleDocument.from(dtoOf(42L));

        assertAll("ArticleIndexDTO → ArticleDocument 字段映射完整",
                () -> assertEquals("42", doc.getId()),
                () -> assertEquals(9L, doc.getAuthorId()),
                () -> assertEquals("alice", doc.getAuthorName()),
                () -> assertEquals("爱丽丝", doc.getAuthorNickname()),
                () -> assertEquals("http://img.blog.com/avatar/9.png", doc.getAuthorAvatar()),
                () -> assertEquals(1234L, doc.getViewCount()),
                () -> assertEquals(56L, doc.getLikeCount()),
                () -> assertEquals(LocalDateTime.of(2026, 12, 26, 9, 0, 0), doc.getPublishedAt()),
                () -> assertEquals(LocalDateTime.of(2024, 5, 1, 12, 0, 0), doc.getUpdatedAt()));
    }

    @Test
    void indexDto_nullInteractionCounts_defaultToZero() {
        ArticleIndexDTO dto = dtoOf(43L);
        dto.setViewCount(null);
        dto.setLikeCount(null);
        ArticleDocument doc = ArticleDocument.from(dto);
        assertEquals(0L, doc.getViewCount());
        assertEquals(0L, doc.getLikeCount());
    }

    @Test
    void publishedEvent_fetchesAuthoritativeArticleAndSaves() {
        ArticleIndexDTO auth = dtoOf(42L);
        auth.setStatus("PUBLISHED");
        auth.setTitle("权威最新标题");
        when(articleInternalClient.getById(42L)).thenReturn(Result.ok(auth));

        service.syncFromEvent(fullEvent());

        ArgumentCaptor<ArticleDocument> captor = ArgumentCaptor.forClass(ArticleDocument.class);
        verify(elasticsearchOperations).save(captor.capture());
        assertEquals("42", captor.getValue().getId());
        assertEquals("权威最新标题", captor.getValue().getTitle());
        assertEquals(9L, captor.getValue().getAuthorId());
    }

    @Test
    void delayedUpdatedEvent_whenArticleIsTakedown_deletesInsteadOfIndexing() {
        ArticleIndexDTO auth = dtoOf(42L);
        auth.setStatus("TAKEDOWN");
        when(articleInternalClient.getById(42L)).thenReturn(Result.ok(auth));

        service.syncFromEvent(fullEvent());

        verify(elasticsearchOperations).delete("42", ArticleDocument.class);
        verify(elasticsearchOperations, never()).save(any(ArticleDocument.class));
    }

    /** B3 核心回归：迟到的 TAKEDOWN 事件遇到已恢复为 PUBLISHED 的权威文章，绝不误删索引。 */
    @Test
    void delayedTakedownEvent_whenArticleAlreadyRestoredPublished_keepsAndSyncsIndex() {
        ArticleEvent delayedTakedown = fullEvent();
        delayedTakedown.setAction(ArticleEvent.Action.TAKEDOWN);
        ArticleIndexDTO auth = dtoOf(42L);
        auth.setStatus("PUBLISHED");
        when(articleInternalClient.getById(42L)).thenReturn(Result.ok(auth));

        service.syncFromEvent(delayedTakedown);

        verify(elasticsearchOperations, never()).delete("42", ArticleDocument.class);
        verify(elasticsearchOperations).save(any(ArticleDocument.class));
    }

    /** B3 核心回归：权威服务不可用时严格抛异常进 MQ 重试/DLQ，绝不盲目写旧事件进 ES。 */
    @Test
    void authoritativeLookupFailure_throwsToTriggerRetryAndDlq_neverWritesStaleEvent() {
        when(articleInternalClient.getById(42L)).thenThrow(new RuntimeException("article-service timeout"));

        BizException ex = assertThrows(BizException.class, () -> service.syncFromEvent(fullEvent()));

        assertEquals(ErrorCode.SERVER_ERROR, ex.getCode());
        verifyNoInteractions(elasticsearchOperations);
    }

    @Test
    void delayedOlderUpdatedEvent_doesNotOverwriteNewerDoc() {
        ArticleIndexDTO auth = dtoOf(42L);
        auth.setStatus("PUBLISHED");
        when(articleInternalClient.getById(42L)).thenReturn(Result.ok(auth));
        ArticleDocument newer = ArticleDocument.builder()
                .id("42")
                .updatedAt(LocalDateTime.of(2026, 12, 26, 12, 0, 0))
                .build();
        when(elasticsearchOperations.get("42", ArticleDocument.class)).thenReturn(newer);

        service.syncFromEvent(fullEvent());

        verify(elasticsearchOperations, never()).save(any(ArticleDocument.class));
    }

    @Test
    void notFoundFromArticleService_deletesIndex() {
        when(articleInternalClient.getById(42L)).thenReturn(Result.fail(ErrorCode.NOT_FOUND, "文章不存在"));

        service.syncFromEvent(fullEvent());

        verify(elasticsearchOperations).delete("42", ArticleDocument.class);
        verify(elasticsearchOperations, never()).save(any(ArticleDocument.class));
    }

    @Test
    void deletedEvent_deletesDocumentById() {
        service.delete(42L);

        verify(elasticsearchOperations).delete("42", ArticleDocument.class);
        verifyNoInteractions(articleInternalClient);
    }

    // ---------- P1-13：缺索引自动建索引、幂等删除与空库 reindex 容错 ----------

    @Test
    void syncFromEvent_whenIndexMissing_createsIndexWithMappingBeforeSave() {
        when(indexOperations.exists()).thenReturn(false);
        ArticleIndexDTO auth = dtoOf(42L);
        auth.setStatus("PUBLISHED");
        when(articleInternalClient.getById(42L)).thenReturn(Result.ok(auth));

        service.syncFromEvent(fullEvent());

        verify(indexOperations).createWithMapping();
        verify(elasticsearchOperations).save(any(ArticleDocument.class));
    }

    @Test
    void delete_whenIndexMissing_isIdempotent_withoutDeleteCall() {
        when(indexOperations.exists()).thenReturn(false);

        service.delete(42L);

        verify(elasticsearchOperations, never()).delete(any(String.class), eq(ArticleDocument.class));
        verify(indexOperations, never()).createWithMapping();
    }

    @Test
    void reindex_onFreshEmptyEs_createsIndexAndSkipsMatchAllClear() {
        when(indexOperations.exists()).thenReturn(false);
        when(articleInternalClient.listPublished(1, 50)).thenReturn(Result.ok(PageResult.of(0, List.of())));

        int count = service.reindex();

        assertEquals(0, count);
        verify(indexOperations).createWithMapping();
        // 新建的空索引无需 matchAll 清空
        verify(elasticsearchOperations, never()).delete(any(Query.class), eq(ArticleDocument.class));
        verify(elasticsearchOperations, never()).save(anyList());
    }

    @Test
    void reindex_whenIndexMissing_pullsAndSavesWithoutClearing() {
        when(indexOperations.exists()).thenReturn(false);
        List<ArticleIndexDTO> page1 = List.of(dtoOf(1L), dtoOf(2L));
        when(articleInternalClient.listPublished(1, 50)).thenReturn(Result.ok(PageResult.of(2, page1)));
        when(elasticsearchOperations.save(anyList())).thenAnswer(inv -> inv.getArgument(0));

        int count = service.reindex();

        assertEquals(2, count);
        verify(indexOperations).createWithMapping();
        verify(elasticsearchOperations, never()).delete(any(Query.class), eq(ArticleDocument.class));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ArticleDocument>> captor =
                (ArgumentCaptor<List<ArticleDocument>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(List.class);
        verify(elasticsearchOperations).save(captor.capture());
        assertEquals(2, captor.getValue().size());
    }

    @Test
    void startupInitialization_createsMissingIndex_andDegradesOnFailure() {
        // 缺索引 → 启动可选初始化创建成功
        when(indexOperations.exists()).thenReturn(false);
        service.run(null);
        verify(indexOperations).createWithMapping();

        // 初始化异常 → 告警不阻断启动
        org.mockito.Mockito.reset(indexOperations);
        when(elasticsearchOperations.indexOps(ArticleDocument.class)).thenThrow(new RuntimeException("es down"));
        org.assertj.core.api.Assertions.assertThatCode(() -> service.run(null)).doesNotThrowAnyException();
    }

    @Test
    void reindex_pullsAllPages_clearsAndSaves() {
        List<ArticleIndexDTO> page1 = new ArrayList<>();
        List<ArticleIndexDTO> page2 = new ArrayList<>();
        for (long i = 1; i <= 50; i++) {
            page1.add(dtoOf(i));
        }
        for (long i = 51; i <= 55; i++) {
            page2.add(dtoOf(i));
        }
        when(articleInternalClient.listPublished(1, 50)).thenReturn(Result.ok(PageResult.of(55, page1)));
        when(articleInternalClient.listPublished(2, 50)).thenReturn(Result.ok(PageResult.of(55, page2)));
        when(elasticsearchOperations.save(anyList())).thenAnswer(inv -> inv.getArgument(0));

        int count = service.reindex();

        assertEquals(55, count);
        // 索引已存在（默认桩）→ 保留 matchAll 清空
        verify(indexOperations, never()).createWithMapping();
        verify(elasticsearchOperations).delete(any(Query.class), eq(ArticleDocument.class));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ArticleDocument>> captor =
                (ArgumentCaptor<List<ArticleDocument>>) (ArgumentCaptor<?>) ArgumentCaptor.forClass(List.class);
        verify(elasticsearchOperations).save(captor.capture());
        assertEquals(55, captor.getValue().size());
        assertEquals("1", captor.getValue().get(0).getId());
        assertEquals("55", captor.getValue().get(54).getId());
    }

    @Test
    void reindex_failsWhenFeignReturnsError() {
        when(articleInternalClient.listPublished(1, 50)).thenReturn(Result.fail(50001, "article down"));

        assertThrows(RuntimeException.class, () -> service.reindex());
        // P1-13 后不再"零 ES 交互"（ensureIndexExists 会检查索引），但绝不写入/清空
        verify(indexOperations, never()).createWithMapping();
        verify(elasticsearchOperations, never()).save(anyList());
        verify(elasticsearchOperations, never()).delete(any(Query.class), eq(ArticleDocument.class));
    }

    private ArticleIndexDTO dtoOf(long id) {
        ArticleIndexDTO dto = new ArticleIndexDTO();
        dto.setId(id);
        dto.setTitle("文章 " + id);
        dto.setSummary("摘要 " + id);
        dto.setContent("正文 " + id);
        dto.setCoverUrl("http://img.blog.com/" + id + ".png");
        dto.setAuthorId(9L);
        dto.setAuthorName("alice");
        dto.setAuthorNickname("爱丽丝");
        dto.setAuthorAvatar("http://img.blog.com/avatar/9.png");
        dto.setCategoryId(7L);
        dto.setCategoryName("后端");
        dto.setTags(List.of("Java"));
        dto.setViewCount(1234L);
        dto.setLikeCount(56L);
        dto.setStatus("PUBLISHED");
        dto.setPublishedAt(LocalDateTime.of(2026, 12, 26, 9, 0, 0));
        dto.setUpdatedAt(LocalDateTime.of(2024, 5, 1, 12, 0, 0));
        return dto;
    }
}
