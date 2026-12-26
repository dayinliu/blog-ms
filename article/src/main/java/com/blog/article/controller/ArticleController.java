package com.blog.article.controller;

import com.blog.article.dto.ArchiveDTO;
import com.blog.article.dto.ArticleAutosaveRequest;
import com.blog.article.dto.ArticleSaveRequest;
import com.blog.article.dto.ArticleTakedownRequest;
import com.blog.article.service.ArticleService;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleCardDTO;
import com.blog.contract.dto.ArticleDetailDTO;
import com.blog.contract.dto.CreatorStatsDTO;
import com.blog.contract.dto.HotAuthorDTO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 文章接口（契约 v2.0）。写操作在 service 层 UserContext.requireOwnerOrAdmin / require 校验；
 * admin/list 与 admin 动作在 controller 层 requireAdmin；公开接口（list/{id}/archives/hot-authors）匿名可访问。
 */
@RestController
@RequestMapping("/api/v1/article")
@RequiredArgsConstructor
public class ArticleController {

    private final ArticleService articleService;

    /** [AUTH] 创建草稿：authorId=当前用户，status=DRAFT。 */
    @PostMapping
    public Result<ArticleDetailDTO> create(@Valid @RequestBody ArticleSaveRequest request) {
        return Result.ok(articleService.create(request));
    }

    /** [OWNER|ADMIN] 更新文章：已发布状态发 article.updated。 */
    @PutMapping("/{id}")
    public Result<ArticleDetailDTO> update(@PathVariable Long id, @Valid @RequestBody ArticleSaveRequest request) {
        return Result.ok(articleService.update(id, request));
    }

    /** [OWNER|ADMIN] 自动保存草稿：字段可空增量落库，标题为空回退「无标题草稿」。 */
    @PutMapping("/{id}/autosave")
    public Result<ArticleDetailDTO> autosave(@PathVariable Long id, @Valid @RequestBody ArticleAutosaveRequest request) {
        return Result.ok(articleService.autosave(id, request));
    }

    /** [OWNER|ADMIN] 逻辑删除 + article.deleted。 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        articleService.delete(id);
        return Result.ok();
    }

    /** [OWNER|ADMIN] 发布：DRAFT/OFFLINE→PUBLISHED（先发后审）+ article.published；TAKEDOWN 普通用户 40301。 */
    @PostMapping("/{id}/publish")
    public Result<ArticleDetailDTO> publish(@PathVariable Long id) {
        return Result.ok(articleService.publish(id));
    }

    /** [OWNER|ADMIN] 自主下架：PUBLISHED→OFFLINE + article.deleted（移出索引）。 */
    @PostMapping("/{id}/withdraw")
    public Result<ArticleDetailDTO> withdraw(@PathVariable Long id) {
        return Result.ok(articleService.withdraw(id));
    }

    /** [OWNER] 违规下架整改申诉：TAKEDOWN→PENDING_REVIEW。 */
    @PostMapping("/{id}/appeal")
    public Result<ArticleDetailDTO> appeal(@PathVariable Long id) {
        return Result.ok(articleService.appeal(id));
    }

    /** [OPT_AUTH] 详情：PUBLISHED 公开（其他态仅本人/ADMIN）；登录态含 liked/favorited/followedAuthor。 */
    @GetMapping("/{id}")
    public Result<ArticleDetailDTO> detail(@PathVariable Long id) {
        return Result.ok(articleService.getDetail(id));
    }

    /** [OPT_AUTH] 公开列表：?page&size&categoryId&tag&keyword&authorId&sort(latest|hot)。 */
    @GetMapping("/list")
    public Result<PageResult<ArticleCardDTO>> list(@RequestParam(defaultValue = "1") int page,
                                                   @RequestParam(defaultValue = "10") int size,
                                                   @RequestParam(required = false) Long categoryId,
                                                   @RequestParam(required = false) String tag,
                                                   @RequestParam(required = false) String keyword,
                                                   @RequestParam(required = false) Long authorId,
                                                   @RequestParam(defaultValue = "latest") String sort) {
        return Result.ok(articleService.listPublic(page, size, categoryId, tag, keyword, authorId, sort));
    }

    /** [AUTH] 创作者中心「我的文章」：全状态分页 ?page&size&status&keyword。 */
    @GetMapping("/my")
    public Result<PageResult<ArticleCardDTO>> my(@RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "10") int size,
                                                 @RequestParam(required = false) String status,
                                                 @RequestParam(required = false) String keyword) {
        return Result.ok(articleService.listMy(page, size, status, keyword));
    }

    /** [AUTH] 创作者中心数据统计 → CreatorStatsDTO（含粉丝数）。 */
    @GetMapping("/my/stats")
    public Result<CreatorStatsDTO> myStats() {
        return Result.ok(articleService.myStats());
    }

    /** [AUTH] 关注动态文章流 ?page&size（已关注作者的 PUBLISHED 文章）。 */
    @GetMapping("/following")
    public Result<PageResult<ArticleCardDTO>> following(@RequestParam(defaultValue = "1") int page,
                                                        @RequestParam(defaultValue = "10") int size) {
        return Result.ok(articleService.listFollowing(page, size));
    }

    /** [OPT_AUTH] 热门作者榜 ?limit=5 → List&lt;HotAuthorDTO&gt;（过滤封禁用户，含粉丝数与关注态）。 */
    @GetMapping("/hot-authors")
    public Result<List<HotAuthorDTO>> hotAuthors(@RequestParam(defaultValue = "5") int limit) {
        return Result.ok(articleService.hotAuthors(limit));
    }

    /** [ADMIN] 全状态分页列表：?page&size&status&reviewStatus&keyword&authorId。 */
    @GetMapping("/admin/list")
    public Result<PageResult<ArticleDetailDTO>> adminList(@RequestParam(defaultValue = "1") int page,
                                                          @RequestParam(defaultValue = "10") int size,
                                                          @RequestParam(required = false) String status,
                                                          @RequestParam(required = false) String reviewStatus,
                                                          @RequestParam(required = false) String keyword,
                                                          @RequestParam(required = false) Long authorId) {
        UserContext.requireAdmin();
        return Result.ok(articleService.listAdmin(page, size, status, reviewStatus, keyword, authorId));
    }

    /** [ADMIN] 事后审核合规：reviewStatus=APPROVED；PENDING_REVIEW 同时恢复 PUBLISHED + article.published。 */
    @PutMapping("/admin/{id}/approve")
    public Result<ArticleDetailDTO> approve(@PathVariable Long id) {
        UserContext.requireAdmin();
        return Result.ok(articleService.approve(id));
    }

    /** [ADMIN] 违规下架：{reason} 必填 → TAKEDOWN + article.takedown。 */
    @PostMapping("/admin/{id}/takedown")
    public Result<ArticleDetailDTO> takedown(@PathVariable Long id, @Valid @RequestBody ArticleTakedownRequest request) {
        UserContext.requireAdmin();
        return Result.ok(articleService.takedown(id, request.getReason()));
    }

    /** [ADMIN] 恢复上架：TAKEDOWN/OFFLINE → PUBLISHED + article.published。 */
    @PostMapping("/admin/{id}/restore")
    public Result<ArticleDetailDTO> restore(@PathVariable Long id) {
        UserContext.requireAdmin();
        return Result.ok(articleService.restore(id));
    }

    /** [PUBLIC] 归档：[{year, months:[{month, items:[{id,title,date}]}]}]。 */
    @GetMapping("/archives")
    public Result<List<ArchiveDTO>> archives() {
        return Result.ok(articleService.archives());
    }
}
