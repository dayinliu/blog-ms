package com.blog.media.service;

import com.blog.common.core.PageResult;
import com.blog.contract.dto.MediaDTO;
import org.springframework.web.multipart.MultipartFile;

/** 媒体服务（契约 v2.0 §3.6）：上传/我的媒体 [AUTH]，列表 [ADMIN]，删除 [OWNER|ADMIN]。 */
public interface MediaService {

    /** 上传图片 [AUTH]（注册用户即可）：白名单校验 → MinIO 对象写入 → 元数据落库（记录 uploaderId）→ MediaDTO。 */
    MediaDTO upload(MultipartFile file);

    /** 我的媒体 [AUTH]：当前登录用户上传的媒体分页，时间倒序。 */
    PageResult<MediaDTO> my(int page, int size);

    /** 全站媒体分页 [ADMIN]，时间倒序。 */
    PageResult<MediaDTO> list(int page, int size);

    /** 删除 [OWNER|ADMIN]：本人或管理员；非本人普通用户 40301；不存在 40401。 */
    void delete(long id);
}
