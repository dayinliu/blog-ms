package com.blog.media.service;

import com.blog.contract.dto.DmPrivateObjectDTO;

/**
 * 私信私有对象无状态存储（DM v1.0 §6.3）：仅供 interaction-service 内部调用。
 * 复用公开路径 5MB+后缀+MIME+魔数+解码与像素上限校验，不写 media_db.media，
 * 不生成公开 URL，私有对象键由服务端生成（dm/yyyy/MM/{uuid}.{ext}）。
 */
public interface PrivateObjectStorageService {

    /** 校验并写入私有桶，返回对象键与已验证元数据；私有桶配置异常或校验失败抛 BizException。 */
    DmPrivateObjectDTO store(byte[] bytes, String name, String contentType);

    /** 读取私有对象字节；对象键非法或读取失败抛 BizException。 */
    byte[] load(String objectKey);

    /** 幂等删除私有对象（对象不存在视为成功）。 */
    void delete(String objectKey);
}
