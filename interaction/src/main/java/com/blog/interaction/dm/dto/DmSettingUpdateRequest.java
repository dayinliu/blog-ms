package com.blog.interaction.dm.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/** 隐私设置更新（DM v1.0 §4.1）：仅本人设置 UPSERT，不获取会话锁。 */
@Data
public class DmSettingUpdateRequest {

    @NotBlank(message = "receivePolicy 不能为空")
    private String receivePolicy;

    @JsonIgnore
    private final List<String> unknownFields = new ArrayList<>();

    @JsonAnySetter
    public void captureUnknown(String name, Object value) {
        unknownFields.add(name);
    }

    @JsonIgnore
    public boolean hasUnknownFields() {
        return !unknownFields.isEmpty();
    }
}
