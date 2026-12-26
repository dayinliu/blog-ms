package com.blog.media.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.media.entity.Media;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 媒体 Mapper（契约 v2.0）。
 *
 * <p>分页用自定义 LIMIT/OFFSET + COUNT SQL（未启用 PaginationInnerInterceptor，
 * 原因见 MybatisPlusConfig）。</p>
 */
public interface MediaMapper extends BaseMapper<Media> {

    /** 管理端全站列表，时间倒序（同秒按 id 倒序稳定排序）。 */
    @Select("SELECT * FROM media ORDER BY created_at DESC, id DESC LIMIT #{offset}, #{size}")
    List<Media> selectPageDesc(@Param("offset") long offset, @Param("size") int size);

    @Select("SELECT COUNT(*) FROM media")
    long countAll();

    /** 我的媒体列表（按上传者过滤），时间倒序。 */
    @Select("SELECT * FROM media WHERE uploader_id = #{uploaderId} "
            + "ORDER BY created_at DESC, id DESC LIMIT #{offset}, #{size}")
    List<Media> selectPageDescByUploader(@Param("uploaderId") long uploaderId,
                                         @Param("offset") long offset,
                                         @Param("size") int size);

    @Select("SELECT COUNT(*) FROM media WHERE uploader_id = #{uploaderId}")
    long countByUploader(@Param("uploaderId") long uploaderId);
}
