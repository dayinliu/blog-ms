package com.blog.interaction.dm.dto;

import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.interaction.dm.entity.DmMessage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** DM DTO Long→String 序列化隔离（DM-M-019）与越权附加字段捕获（DM-M-018）单测。 */
class DmDtoSerializationTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void dmLongIdsSerializeAsStringsWhileGlobalAuthorStatsRemainsNumeric() throws Exception {
        long bigId = 9007199254740993123L; // > Number.MAX_SAFE_INTEGER
        DmMessage msg = new DmMessage();
        msg.setId(bigId);
        msg.setConversationId(bigId - 1);
        msg.setSenderId(101L);
        msg.setRecipientId(102L);
        msg.setMsgType("IMAGE");
        msg.setMediaId(bigId - 2);
        msg.setCreatedAt(LocalDateTime.of(2026, 12, 30, 13, 0, 0));

        JsonNode dmJson = mapper.readTree(mapper.writeValueAsString(DmMessageDTO.of(msg)));
        assertThat(dmJson.path("id").isTextual()).isTrue();
        assertThat(dmJson.path("id").asText()).isEqualTo(String.valueOf(bigId));
        assertThat(dmJson.path("conversationId").isTextual()).isTrue();
        assertThat(dmJson.path("mediaId").isTextual()).isTrue();
        assertThat(dmJson.path("imageUrl").asText()).isEqualTo("/api/v1/interaction/dm/messages/" + bigId + "/image");

        // 撤回占位脱敏
        msg.setRecalledAt(LocalDateTime.of(2026, 12, 30, 13, 0, 30));
        JsonNode recalledJson = mapper.readTree(mapper.writeValueAsString(DmMessageDTO.recalledPlaceholder(msg)));
        assertThat(recalledJson.path("text").isNull()).isTrue();
        assertThat(recalledJson.path("mediaId").isNull()).isTrue();
        assertThat(recalledJson.path("imageUrl").isNull()).isTrue();
        assertThat(recalledJson.path("recallDeadline").isNull()).isTrue();

        // 既有 AuthorStatsDTO 的 Long 仍保持数字契约（未改全局 ObjectMapper）
        AuthorStatsDTO stats = new AuthorStatsDTO(101L, null, null, null, null, null, 5L, 3L, true);
        JsonNode statsJson = mapper.readTree(mapper.writeValueAsString(stats));
        assertThat(statsJson.path("userId").isNumber()).isTrue();
        assertThat(statsJson.path("followerCount").isNumber()).isTrue();
    }

    @Test
    void unknownSpoofedFieldsAreCapturedOnSendRequest() throws Exception {
        String json = "{\"peerId\":\"102\",\"clientMsgId\":\"c402046a-3bde-47f1-a430-e19bf19b1ec3\","
                + "\"type\":\"TEXT\",\"text\":\"hi\",\"senderId\":\"999\",\"unlocked\":true}";
        DmSendMessageRequest req = mapper.readValue(json, DmSendMessageRequest.class);
        assertThat(req.hasUnknownFields()).isTrue();
    }
}
