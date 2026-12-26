package com.blog.search.service.impl;

import co.elastic.clients.elasticsearch._types.FieldValue;
import com.blog.common.core.PageResult;
import com.blog.search.dto.SearchHitDTO;
import com.blog.search.entity.ArticleDocument;
import com.blog.search.service.SearchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.SearchHit;
import org.springframework.data.elasticsearch.core.SearchHits;
import org.springframework.data.elasticsearch.core.query.HighlightQuery;
import org.springframework.data.elasticsearch.core.query.highlight.Highlight;
import org.springframework.data.elasticsearch.core.query.highlight.HighlightField;
import org.springframework.data.elasticsearch.core.query.highlight.HighlightParameters;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 搜索查询实现：multi_match(title^3, summary, content) + categoryId 过滤 + 高亮。
 * <p>ES 不可用时查询降级：返回空结果并记录日志，不向调用方抛 500。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchServiceImpl implements SearchService {

    private static final int DEFAULT_SIZE = 10;
    private static final int MAX_SIZE = 100;
    private static final int SUGGEST_LIMIT = 8;
    private static final int HIGHLIGHT_FRAGMENT_SIZE = 150;

    private final ElasticsearchOperations elasticsearchOperations;

    @Override
    public PageResult<SearchHitDTO> search(String q, Integer page, Integer size, Long categoryId) {
        String keyword = q == null ? "" : q.trim();
        int pageNo = (page == null || page < 1) ? 1 : page;
        int pageSize = (size == null || size < 1) ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
        if (keyword.isEmpty()) {
            return PageResult.of(0, List.of());
        }
        try {
            NativeQuery query = NativeQuery.builder()
                    .withQuery(b -> categoryId == null
                            ? b.multiMatch(m -> m.query(keyword).fields("title^3", "summary", "content"))
                            : b.bool(bb -> bb
                                    .must(m -> m.multiMatch(mm -> mm.query(keyword).fields("title^3", "summary", "content")))
                                    .filter(f -> f.term(t -> t.field("categoryId").value(FieldValue.of(categoryId)))))
                    )
                    .withHighlightQuery(new HighlightQuery(
                            new Highlight(
                                    HighlightParameters.builder()
                                            .withPreTags("<em>")
                                            .withPostTags("</em>")
                                            .withFragmentSize(HIGHLIGHT_FRAGMENT_SIZE)
                                            .build(),
                                    List.of(new HighlightField("title"), new HighlightField("summary"))),
                            ArticleDocument.class))
                    .withPageable(PageRequest.of(pageNo - 1, pageSize))
                    .withTrackTotalHits(true)
                    .build();
            SearchHits<ArticleDocument> hits = elasticsearchOperations.search(query, ArticleDocument.class);
            List<SearchHitDTO> list = hits.getSearchHits().stream().map(this::toHitDTO).toList();
            return PageResult.of(hits.getTotalHits(), list);
        } catch (Exception e) {
            log.warn("搜索降级：ES 不可用，返回空结果。q={}", keyword, e);
            return PageResult.of(0, List.of());
        }
    }

    @Override
    public List<String> suggest(String q) {
        String keyword = q == null ? "" : q.trim();
        if (keyword.isEmpty()) {
            return List.of();
        }
        try {
            NativeQuery query = NativeQuery.builder()
                    .withQuery(b -> b.match(m -> m.field("title").query(keyword)))
                    .withPageable(PageRequest.of(0, SUGGEST_LIMIT))
                    .build();
            SearchHits<ArticleDocument> hits = elasticsearchOperations.search(query, ArticleDocument.class);
            return hits.getSearchHits().stream()
                    .map(SearchHit::getContent)
                    .filter(Objects::nonNull)
                    .map(ArticleDocument::getTitle)
                    .filter(Objects::nonNull)
                    .distinct()
                    .limit(SUGGEST_LIMIT)
                    .toList();
        } catch (Exception e) {
            log.warn("联想词降级：ES 不可用，返回空列表。q={}", keyword, e);
            return List.of();
        }
    }

    /** 文档 + 高亮 → 契约 DTO；无高亮片段时 highlight 置 null。 */
    private SearchHitDTO toHitDTO(SearchHit<ArticleDocument> hit) {
        ArticleDocument doc = hit.getContent();
        Map<String, List<String>> highlight = hit.getHighlightFields();
        return SearchHitDTO.builder()
                .id(parseId(doc.getId()))
                .title(doc.getTitle())
                .summary(doc.getSummary())
                .coverUrl(doc.getCoverUrl())
                .categoryName(doc.getCategoryName())
                .tags(doc.getTags())
                .createdAt(doc.getUpdatedAt())
                .highlight(highlight == null || highlight.isEmpty() ? null : highlight)
                .authorId(doc.getAuthorId())
                .authorNickname(doc.getAuthorNickname())
                .authorAvatar(doc.getAuthorAvatar())
                .viewCount(doc.getViewCount())
                .likeCount(doc.getLikeCount())
                .publishedAt(doc.getPublishedAt())
                .build();
    }

    private Long parseId(String id) {
        if (id == null) {
            return null;
        }
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            log.warn("非法文档 id，无法转回 Long: {}", id);
            return null;
        }
    }
}
