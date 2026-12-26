package com.blog.article.controller;

import com.blog.article.dto.CategoryCreateRequest;
import com.blog.article.dto.CategoryDTO;
import com.blog.article.service.CategoryService;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 分类接口（契约 v1.0）。 */
@RestController
@RequestMapping("/api/v1/category")
@RequiredArgsConstructor
public class CategoryController {

    private final CategoryService categoryService;

    /** 公开：→ List&lt;CategoryDTO{id,name,count}&gt;。 */
    @GetMapping("/list")
    public Result<List<CategoryDTO>> list() {
        return Result.ok(categoryService.list());
    }

    /** [ADMIN] 创建分类：{name}。 */
    @PostMapping
    public Result<CategoryDTO> create(@Valid @RequestBody CategoryCreateRequest request) {
        UserContext.requireAdmin();
        return Result.ok(categoryService.create(request.getName()));
    }
}
