package com.blog.interaction.dm.service;

import com.blog.interaction.dm.entity.DmMessage;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** STRANGER/PRIMARY 分组、会话状态与脱敏摘要单测。 */
class DmConversationStateSupportTest {

    @Test
    void strangerPredicateMatchesDesignFormula() {
        LocalDateTime t = LocalDateTime.now();
        // 对方已首发、我未发、我未关注、未解锁 -> STRANGER
        assertThat(DmConversationStateSupport.isStranger(null, null, t, false)).isTrue();
        // 我已关注 -> PRIMARY
        assertThat(DmConversationStateSupport.isStranger(null, null, t, true)).isFalse();
        // 已解锁 -> PRIMARY
        assertThat(DmConversationStateSupport.isStranger(t, null, t, false)).isFalse();
        // 我已首发等待对方 -> PRIMARY
        assertThat(DmConversationStateSupport.isStranger(null, t, null, false)).isFalse();
        // 双方均未发 -> PRIMARY
        assertThat(DmConversationStateSupport.isStranger(null, null, null, false)).isFalse();
    }

    @Test
    void resolveStateAndWaitingForReply() {
        LocalDateTime t = LocalDateTime.now();
        assertThat(DmConversationStateSupport.resolveState(t, t, t, true)).isEqualTo("BLOCKED");
        assertThat(DmConversationStateSupport.resolveState(t, t, null, false)).isEqualTo("OPEN");
        assertThat(DmConversationStateSupport.resolveState(null, t, null, false)).isEqualTo("WAIT_PEER");
        assertThat(DmConversationStateSupport.resolveState(null, null, t, false)).isEqualTo("WAIT_ME");
        assertThat(DmConversationStateSupport.resolveState(null, null, null, false)).isEqualTo("NEW");

        assertThat(DmConversationStateSupport.isWaitingForReply(null, t, null)).isTrue();
        assertThat(DmConversationStateSupport.isWaitingForReply(t, t, null)).isFalse();
    }

    @Test
    void buildSummaryHandlesRecalledImageAndLongUnicodeText() {
        assertThat(DmConversationStateSupport.buildSummary(null, 1L)).isNull();

        DmMessage recalledByMe = new DmMessage();
        recalledByMe.setSenderId(1L);
        recalledByMe.setRecalledAt(LocalDateTime.now());
        recalledByMe.setTextBody("secret");
        assertThat(DmConversationStateSupport.buildSummary(recalledByMe, 1L)).isEqualTo("你撤回了一条消息");
        assertThat(DmConversationStateSupport.buildSummary(recalledByMe, 2L)).isEqualTo("对方撤回了一条消息");

        DmMessage img = new DmMessage();
        img.setSenderId(1L);
        img.setMsgType("IMAGE");
        assertThat(DmConversationStateSupport.buildSummary(img, 2L)).isEqualTo("[图片消息]");

        DmMessage longEmoji = new DmMessage();
        longEmoji.setSenderId(1L);
        longEmoji.setMsgType("TEXT");
        longEmoji.setTextBody("😀".repeat(80));
        String summary = DmConversationStateSupport.buildSummary(longEmoji, 2L);
        assertThat(summary.codePointCount(0, summary.length())).isEqualTo(60);
    }
}
