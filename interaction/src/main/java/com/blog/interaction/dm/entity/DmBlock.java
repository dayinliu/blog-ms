package com.blog.interaction.dm.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 私信单向拉黑关系（interaction_db.dm_block，DM v1.0 §3.2）：双列主键 + 反向索引。 */
@Data
@TableName("dm_block")
public class DmBlock {

    private Long blockerId;

    private Long blockedId;

    private LocalDateTime createdAt;
}
