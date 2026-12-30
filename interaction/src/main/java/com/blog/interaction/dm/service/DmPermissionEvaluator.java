package com.blog.interaction.dm.service;

import com.blog.interaction.dm.entity.DmConversation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 四层发送权限裁决（DM v1.0 §2.1）：身份/封禁（DmUserValidator，锁外）→ 双向拉黑 →
 * 接收方三档隐私 → 陌生人首发限制。纯逻辑组件：输入会话行（锁内最新态）、
 * 双向拉黑检查、接收方隐私与关注关系，输出可发送性；不访问数据库，便于单测。
 */
@Slf4j
@Component
public class DmPermissionEvaluator {

    /** 权限裁决结果：persistUnlockOnSuccess = 本次成功发送需同事务持久化永久解锁。 */
    public record Decision(boolean canText, boolean canImage, String reason, boolean unlocked,
                           boolean persistUnlockOnSuccess) {

        static Decision allow(boolean unlockedNow, boolean persistUnlock) {
            return new Decision(true, true, null, unlockedNow, persistUnlock);
        }

        static Decision textOnly(boolean unlockedNow, boolean persistUnlock) {
            return new Decision(true, false, null, unlockedNow, persistUnlock);
        }

        static Decision deny(String reason, boolean unlockedNow) {
            return new Decision(false, false, reason, unlockedNow, false);
        }
    }

    /**
     * 发送前权限裁决（L2~L4，L1 身份与封禁由调用方在锁外完成）。
     *
     * @param conversation           会话行（锁内最新态；null 表示尚无会话记录）
     * @param senderId               发送者（当前登录用户）
     * @param recipientId            接收者
     * @param blockedEitherWay       双向拉黑当前读（拉黑时已同步解关，此处再核验）
     * @param recipientPolicy        接收方 receive_policy（FOR SHARE 当前读，缺失按 ALL）
     * @param recipientFollowsSender 接收方当前关注发送方
     * @param imageRequested         本次是否图片发送
     */
    public Decision evaluate(DmConversation conversation, long senderId, long recipientId,
                             boolean blockedEitherWay, String recipientPolicy,
                             boolean recipientFollowsSender, boolean imageRequested) {
        boolean unlockedNow = conversation != null && conversation.isUnlocked();
        // L2 双向拉黑：双方均禁止新增发送与关注
        if (blockedEitherWay) {
            return Decision.deny("由于对方或你的隐私设置，暂时无法发送消息", unlockedNow);
        }
        // L3 接收方三档隐私（仅裁决 发送方 A → 接收方 B 方向）
        String policy = recipientPolicy == null ? "ALL" : recipientPolicy;
        switch (policy) {
            case "NONE" -> {
                return Decision.deny("对方暂不接收私信", unlockedNow);
            }
            case "FOLLOWING_ONLY" -> {
                if (!recipientFollowsSender) {
                    return Decision.deny("对方仅接收关注的人的私信", unlockedNow);
                }
            }
            default -> {
                // ALL：进入 L4
            }
        }
        // L4 陌生人限制
        if (unlockedNow) {
            // OPEN：永久解锁只解除 L4；取关/撤回不回退解锁
            return Decision.allow(true, false);
        }
        if (recipientFollowsSender) {
            // B 当前关注 A：允许文本与图片，成功发送时持久化解锁（P-013/P-014/P-015）
            return Decision.allow(false, true);
        }
        if (conversation == null) {
            // 双方均无消息：仅允许 A 首发一条纯文本
            return imageRequested
                    ? Decision.deny("陌生人之间需先发送一条文字消息", false)
                    : Decision.textOnly(false, false);
        }
        LocalDateTime senderFirstSentAt = conversation.firstSentAtOf(senderId);
        LocalDateTime recipientFirstSentAt = conversation.firstSentAtOf(recipientId);
        boolean senderSent = senderFirstSentAt != null;
        boolean recipientSent = recipientFirstSentAt != null;
        if (recipientSent) {
            // B 已向 A 首发等待 A 回复：允许文本或图片回复，成功后永久解锁
            return Decision.allow(false, true);
        }
        if (!senderSent) {
            // 双方均未发送过：仅允许 A 首发一条纯文本
            return imageRequested
                    ? Decision.deny("陌生人之间需先发送一条文字消息", false)
                    : Decision.textOnly(false, false);
        }
        // A 已首发，B 尚未回复或回关：禁止继续发送；撤回不重置首发额度
        return Decision.deny("对方回复或关注你后，可继续发送消息", false);
    }
}
