package com.blog.interaction.dm.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/** 阅读游标提交（DM v1.0 §4.1）：单调递增，必须属于当前会话；使用 String 承接以将非法值稳定映射为 40001。 */
@Data
public class DmReadRequest {

    @NotBlank(message = "lastReadId 不能为空")
    private String lastReadId;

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
