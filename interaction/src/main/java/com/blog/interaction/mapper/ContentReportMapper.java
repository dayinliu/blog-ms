package com.blog.interaction.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.interaction.entity.ContentReport;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 内容举报 Mapper：通用 CRUD 走 BaseMapper；在途查重走当前读防 REPEATABLE READ 穿透（DM-G-008）。 */
public interface ContentReportMapper extends BaseMapper<ContentReport> {

    /** 当前读查询同一举报人对同一目标的在途举报（PENDING / PROCESSING），防并发重复创建。 */
    @Select("SELECT id FROM content_report WHERE reporter_id = #{reporterId} "
            + "AND target_type = #{targetType} AND target_id = #{targetId} "
            + "AND status IN ('PENDING', 'PROCESSING') LIMIT 1 FOR UPDATE")
    List<Long> lockInFlightReportIds(@Param("reporterId") long reporterId,
                                     @Param("targetType") String targetType,
                                     @Param("targetId") long targetId);
}
