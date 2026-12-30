package com.blog.interaction.dm.service;

import com.blog.interaction.dm.entity.DmConversation;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** 四层发送权限全路径单测（覆盖 DM-P-006 ~ DM-P-027）。 */
class DmPermissionEvaluatorTest {

    private static final long A = 101L;
    private static final long B = 102L;
    private final DmPermissionEvaluator evaluator = new DmPermissionEvaluator();

    private static DmConversation conv(LocalDateTime aFirst, LocalDateTime bFirst, LocalDateTime unlocked) {
        DmConversation c = new DmConversation();
        c.setId(501L);
        c.setUserLo(A);
        c.setUserHi(B);
        c.setLoFirstSentAt(aFirst);
        c.setHiFirstSentAt(bFirst);
        c.setUnlockedAt(unlocked);
        return c;
    }

    @Test
    void blockedOverridesEverythingEvenWhenOpen() {
        DmConversation open = conv(LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now());
        DmPermissionEvaluator.Decision d = evaluator.evaluate(open, A, B, true, "ALL", true, false);
        assertThat(d.canText()).isFalse();
        assertThat(d.canImage()).isFalse();
    }

    @Test
    void nonePolicyDeniesEvenWhenUnlocked() {
        DmConversation open = conv(LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now());
        DmPermissionEvaluator.Decision d = evaluator.evaluate(open, A, B, false, "NONE", true, false);
        assertThat(d.canText()).isFalse();
        assertThat(d.canImage()).isFalse();
    }

    @Test
    void followingOnlyRequiresRecipientFollowsSender() {
        DmPermissionEvaluator.Decision denied = evaluator.evaluate(null, A, B, false, "FOLLOWING_ONLY", false, false);
        assertThat(denied.canText()).isFalse();
        DmPermissionEvaluator.Decision allowed = evaluator.evaluate(null, A, B, false, "FOLLOWING_ONLY", true, true);
        assertThat(allowed.canText()).isTrue();
        assertThat(allowed.canImage()).isTrue();
        assertThat(allowed.unlocked()).isFalse();
        assertThat(allowed.persistUnlockOnSuccess()).isTrue();
    }

    @Test
    void recipientFollowsSenderWithoutUnlockReportsUnlockedFalse() {
        // S3：对端已关注我、未建会话或 unlockedAt == null，发消息前 unlocked 必须为 false
        DmPermissionEvaluator.Decision s3NoConv = evaluator.evaluate(null, A, B, false, "ALL", true, false);
        assertThat(s3NoConv.canText()).isTrue();
        assertThat(s3NoConv.canImage()).isTrue();
        assertThat(s3NoConv.unlocked()).isFalse();
        assertThat(s3NoConv.persistUnlockOnSuccess()).isTrue();

        DmConversation notUnlocked = conv(LocalDateTime.now(), null, null);
        DmPermissionEvaluator.Decision s3WithConv = evaluator.evaluate(notUnlocked, A, B, false, "ALL", true, true);
        assertThat(s3WithConv.canText()).isTrue();
        assertThat(s3WithConv.canImage()).isTrue();
        assertThat(s3WithConv.unlocked()).isFalse();
        assertThat(s3WithConv.persistUnlockOnSuccess()).isTrue();
    }

    @Test
    void newConversationAllowsOneTextOnlyAndDeniesImage() {
        DmPermissionEvaluator.Decision text = evaluator.evaluate(null, A, B, false, "ALL", false, false);
        assertThat(text.canText()).isTrue();
        assertThat(text.canImage()).isFalse();
        assertThat(text.persistUnlockOnSuccess()).isFalse();

        DmPermissionEvaluator.Decision image = evaluator.evaluate(null, A, B, false, "ALL", false, true);
        assertThat(image.canText()).isFalse();
        assertThat(image.canImage()).isFalse();
    }

    @Test
    void waitBDeniesSecondMessageFromAAndAllowsTextOrImageReplyFromB() {
        DmConversation waitB = conv(LocalDateTime.now(), null, null);
        // A 再发被拒
        DmPermissionEvaluator.Decision aSecond = evaluator.evaluate(waitB, A, B, false, "ALL", false, false);
        assertThat(aSecond.canText()).isFalse();
        assertThat(aSecond.canImage()).isFalse();

        // B 回复文本/图片均允许且持久化解锁，但在发送成功前 unlocked 仍为 false
        DmPermissionEvaluator.Decision bReply = evaluator.evaluate(waitB, B, A, false, "ALL", false, true);
        assertThat(bReply.canText()).isTrue();
        assertThat(bReply.canImage()).isTrue();
        assertThat(bReply.unlocked()).isFalse();
        assertThat(bReply.persistUnlockOnSuccess()).isTrue();
    }

    @Test
    void openStaysUnlockedEvenAfterUnfollow() {
        DmConversation open = conv(LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now());
        DmPermissionEvaluator.Decision d = evaluator.evaluate(open, A, B, false, "ALL", false, true);
        assertThat(d.canText()).isTrue();
        assertThat(d.canImage()).isTrue();
        assertThat(d.unlocked()).isTrue();
        assertThat(d.persistUnlockOnSuccess()).isFalse();
    }
}
