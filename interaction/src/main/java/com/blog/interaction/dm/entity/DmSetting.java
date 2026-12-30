package com.blog.interaction.dm.entity;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 私信接收隐私设置（interaction_db.dm_setting，DM v1.0 §3.2）：每用户一行，缺失视为 ALL。 */
@Data
@TableName("dm_setting")
public class DmSetting {

    @TableId
    private Long userId;

    /** ALL / FOLLOWING_ONLY / NONE。 */
    private String receivePolicy;

    private LocalDateTime updatedAt;
}
