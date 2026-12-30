package com.blog.contract.feign;

import com.blog.common.core.Result;
import com.blog.contract.dto.DmPrivateObjectDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * interaction-service → media-service 私信私有对象内部契约（DM v1.0 §6.3）。
 * 仅供内网 interaction-service 调用：无状态 POST/GET/DELETE，不写 media_db.media。
 *
 * <p>上传使用 application/octet-stream 二进制体（避免 Feign multipart 编码依赖），
 * 文件名与声明 Content-Type 通过查询参数传递，media-service 侧执行完整校验链。</p>
 */
@FeignClient(name = "media-service", contextId = "mediaPrivateInternal")
public interface MediaPrivateClient {

    /** 内部服务共享令牌请求头（严禁记录值到日志）。 */
    String INTERNAL_SERVICE_TOKEN_HEADER = "X-Internal-Service-Token";

    /** 上传私有图片对象：完整执行 5MB+后缀+MIME+魔数+解码与像素上限校验。 */
    @PostMapping(value = "/internal/media/private/objects",
            consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    Result<DmPrivateObjectDTO> upload(@RequestBody byte[] bytes,
                                      @RequestParam("name") String name,
                                      @RequestParam("contentType") String contentType);

    /** 读取私有对象字节（内部受控，返回 ResponseEntity 以便校验 HTTP 状态与 Content-Type）。 */
    @GetMapping("/internal/media/private/objects")
    ResponseEntity<byte[]> download(@RequestParam("objectKey") String objectKey);

    /** 幂等删除私有对象（对象不存在视为成功）。 */
    @DeleteMapping("/internal/media/private/objects")
    Result<Void> delete(@RequestParam("objectKey") String objectKey);
}
