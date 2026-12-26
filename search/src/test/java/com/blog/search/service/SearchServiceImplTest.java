package com.blog.search.service;

import com.blog.common.core.PageResult;
import com.blog.search.dto.SearchHitDTO;
import com.blog.search.entity.ArticleDocument;
import com.blog.search.service.impl.SearchServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.query.Query;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 纯 Mockito 单测：不连 ES，降级行为与结果映射。 */
class SearchServiceImplTest {

    private ElasticsearchOperations elasticsearchOperations;
    private SearchService service;

    @BeforeEach
    void setUp() {
        elasticsearchOperations = mock(ElasticsearchOperations.class);
        service = new SearchServiceImpl(elasticsearchOperations);
    }

    private ArticleDocument doc() {
        return ArticleDocument.builder()
                .id("42")
                .title("Spring Boot 入门")
                .summary("本文介绍 Spring Boot")
                .content("Spring Boot 是一个 Java 框架")
                .coverUrl("http://img.blog.com/42.png")
                .authorId(9L)
                .authorName("alice")
                .authorNickname("爱丽丝")
                .authorAvatar("http://img.blog.com/avatar/9.png")
                .categoryId(7L)
                .categoryName("后端")
                .tags(List.of("Java", "Spring"))
                .viewCount(1234L)
                .likeCount(56L)
                .updatedAt(LocalDateTime.of(2024, 5, 1, 12, 0, 0))
                .publishedAt(LocalDateTime.of(2026, 12, 26, 9, 0, 0))
                .build();
    }

    @Test
    void search_mapsDocFieldsAndHighlight() {
        @SuppressWarnings("unchecked")
        SearchHit<ArticleDocument> hit = mock(SearchHit.class);
        @SuppressWarnings("unchecked")
        SearchHits<ArticleDocument> hits = mock(SearchHits.class);
        doReturn(doc()).when(hit).getContent();
        doReturn(Map.of("title", List.of("<em>Spring</em> Boot 入门"),
                "summary", List.of("本文介绍 <em>Spring</em> Boot"))).when(hit).getHighlightFields();
        doReturn(List.of(hit)).when(hits).getSearchHits();
        when(hits.getTotalHits()).thenReturn(1L);
        when(elasticsearchOperations.search(any(Query.class), eq(ArticleDocument.class))).thenReturn(hits);

        PageResult<SearchHitDTO> result = service.search("Spring", 1, 10, 7L);

        assertEquals(1, result.getTotal());
        SearchHitDTO dto = result.getList().get(0);
        assertEquals(42L, dto.getId());
        assertEquals("Spring Boot 入门", dto.getTitle());
        assertEquals("后端", dto.getCategoryName());
        assertEquals(List.of("Java", "Spring"), dto.getTags());
        assertEquals(LocalDateTime.of(2024, 5, 1, 12, 0, 0), dto.getCreatedAt());
        // 契约 v2.0 扩展字段：作者画像 + 互动数 + 发布时间
        assertEquals(9L, dto.getAuthorId());
        assertEquals("爱丽丝", dto.getAuthorNickname());
        assertEquals("http://img.blog.com/avatar/9.png", dto.getAuthorAvatar());
        assertEquals(1234L, dto.getViewCount());
        assertEquals(56L, dto.getLikeCount());
        assertEquals(LocalDateTime.of(2026, 12, 26, 9, 0, 0), dto.getPublishedAt());
        assertNotNull(dto.getHighlight());
        assertEquals("<em>Spring</em> Boot 入门", dto.getHighlight().get("title").get(0));
        assertEquals("本文介绍 <em>Spring</em> Boot", dto.getHighlight().get("summary").get(0));

        // 查询参数：page=1 → PageRequest.of(0, 10)
        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        verify(elasticsearchOperations).search(queryCaptor.capture(), eq(ArticleDocument.class));
        assertEquals(PageRequest.of(0, 10), queryCaptor.getValue().getPageable());
        assertTrue(queryCaptor.getValue() instanceof NativeQuery);
    }

    @Test
    void search_noHighlight_setsHighlightNull() {
        @SuppressWarnings("unchecked")
        SearchHit<ArticleDocument> hit = mock(SearchHit.class);
        @SuppressWarnings("unchecked")
        SearchHits<ArticleDocument> hits = mock(SearchHits.class);
        doReturn(doc()).when(hit).getContent();
        doReturn(Map.of()).when(hit).getHighlightFields();
        doReturn(List.of(hit)).when(hits).getSearchHits();
        when(hits.getTotalHits()).thenReturn(1L);
        when(elasticsearchOperations.search(any(Query.class), eq(ArticleDocument.class))).thenReturn(hits);

        PageResult<SearchHitDTO> result = service.search("Spring", 1, 10, null);

        assertNull(result.getList().get(0).getHighlight());
    }

    @Test
    void search_esDown_degradesToEmptyPageResult() {
        when(elasticsearchOperations.search(any(Query.class), eq(ArticleDocument.class)))
                .thenThrow(new RuntimeException("Connection refused"));

        PageResult<SearchHitDTO> result = service.search("Spring", 1, 10, null);

        assertEquals(0, result.getTotal());
        assertTrue(result.getList().isEmpty());
    }

    @Test
    void search_blankQuery_returnsEmptyWithoutTouchingEs() {
        PageResult<SearchHitDTO> result = service.search("   ", 1, 10, null);

        assertEquals(0, result.getTotal());
        assertTrue(result.getList().isEmpty());
        verifyNoInteractions(elasticsearchOperations);
    }

    @Test
    void suggest_esDown_degradesToEmptyList() {
        when(elasticsearchOperations.search(any(Query.class), eq(ArticleDocument.class)))
                .thenThrow(new RuntimeException("Connection refused"));

        List<String> result = service.suggest("Spring");

        assertTrue(result.isEmpty());
    }

    @Test
    void suggest_returnsAtMostEightTitles() {
        @SuppressWarnings("unchecked")
        SearchHit<ArticleDocument> hit = mock(SearchHit.class);
        @SuppressWarnings("unchecked")
        SearchHits<ArticleDocument> hits = mock(SearchHits.class);
        doReturn(doc()).when(hit).getContent();
        doReturn(Map.of()).when(hit).getHighlightFields();
        doReturn(List.of(hit)).when(hits).getSearchHits();
        when(hits.getTotalHits()).thenReturn(1L);
        when(elasticsearchOperations.search(any(Query.class), eq(ArticleDocument.class))).thenReturn(hits);

        ArgumentCaptor<Query> queryCaptor = ArgumentCaptor.forClass(Query.class);
        List<String> titles = service.suggest("Spring");

        assertEquals(List.of("Spring Boot 入门"), titles);
        verify(elasticsearchOperations).search(queryCaptor.capture(), eq(ArticleDocument.class));
        assertEquals(PageRequest.of(0, 8), queryCaptor.getValue().getPageable());
    }
}
