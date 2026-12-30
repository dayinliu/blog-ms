package com.blog.interaction.dm.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.blog.interaction.dm.entity.DmSetting;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 私信隐私设置 Mapper（DM v1.0 §2.5.3）：发送方持锁期间对接收方设置仅 FOR SHARE。 */
@Mapper
public interface DmSettingMapper extends BaseMapper<DmSetting> {

    /** 接收方设置共享读（S1：缺失按 ALL，不补写默认行）。 */
    @Select("SELECT user_id, receive_policy, updated_at FROM dm_setting WHERE user_id = #{userId} FOR SHARE")
    DmSetting selectByUserIdForShare(@Param("userId") long userId);

    /** 本人隐私设置 UPSERT（不获取会话锁）。 */
    @org.apache.ibatis.annotations.Insert("INSERT INTO dm_setting(user_id, receive_policy, updated_at) "
            + "VALUES(#{userId}, #{receivePolicy}, CURRENT_TIMESTAMP(3)) "
            + "ON DUPLICATE KEY UPDATE receive_policy = #{receivePolicy}, updated_at = CURRENT_TIMESTAMP(3)")
    int upsertPolicy(@Param("userId") long userId, @Param("receivePolicy") String receivePolicy);
}
