package com.blog.search.service;

import com.blog.common.core.PageResult;
import com.blog.search.dto.SearchHitDTO;

import java.util.List;

/** 搜索查询（读路径）。ES 不可用时查询降级返回空结果，不抛 500。 */
public interface SearchService {

    /**
     * 全文检索：multi_match(title^3, summary, content)，categoryId 可选过滤，title+summary 高亮（{@code <em>}，fragment 150）。
     *
     * @param q          关键词（空则返回空结果）
     * @param page       页码（1 起）
     * @param size       每页条数（默认 10，上限 100）
     * @param categoryId 分类过滤，可空
     */
    PageResult<SearchHitDTO> search(String q, Integer page, Integer size, Long categoryId);

    /** 搜索联想：title match 前 8 条标题。 */
    List<String> suggest(String q);
}
