package com.blog.media.controller;

import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.contract.dto.MediaDTO;
import com.blog.media.service.MediaService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 媒体接口（契约 v2.0 §3.6，前缀 /api/v1/media）。
 * 身份由 service 层读网关身份头校验：上传/我的媒体 [AUTH]，列表 [ADMIN]，删除 [OWNER|ADMIN]。
 */
@RestController
@RequestMapping("/api/v1/media")
@RequiredArgsConstructor
public class MediaController {

    private final MediaService mediaService;

    /** 上传图片 [AUTH]：multipart file，白名单 jpg/jpeg/png/webp/gif ≤5MB，记录 uploaderId → MediaDTO。 */
    @PostMapping("/upload")
    public Result<MediaDTO> upload(@RequestParam("file") MultipartFile file) {
        return Result.ok(mediaService.upload(file));
    }

    /** 我的媒体 [AUTH]：当前登录用户上传的媒体分页 ?page&size 时间倒序。 */
    @GetMapping("/my")
    public Result<PageResult<MediaDTO>> my(@RequestParam(defaultValue = "1") int page,
                                           @RequestParam(defaultValue = "10") int size) {
        return Result.ok(mediaService.my(page, size));
    }

    /** 全站媒体分页 [ADMIN]：?page&size 时间倒序 → PageResult&lt;MediaDTO&gt;。 */
    @GetMapping("/list")
    public Result<PageResult<MediaDTO>> list(@RequestParam(defaultValue = "1") int page,
                                             @RequestParam(defaultValue = "10") int size) {
        return Result.ok(mediaService.list(page, size));
    }

    /** 删除 [OWNER|ADMIN]：本人或管理员；非本人普通用户 40301；不存在 40401。 */
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        mediaService.delete(id);
        return Result.ok();
    }
}
