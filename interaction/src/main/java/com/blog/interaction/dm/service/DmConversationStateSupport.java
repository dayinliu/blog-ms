package com.blog.interaction.dm.service;

import com.blog.interaction.dm.entity.DmMessage;

import java.time.LocalDateTime;

/**
 * 私信会话分组（PRIMARY/STRANGER）与状态判定公共函数（DM v1.0 §2.2/§2.3）。
 * 统一服务收件箱分页、折叠摘要与未读汇总，避免口径漂移。
 */
public final class DmConversationStateSupport {

    public static final String BOX_PRIMARY = "PRIMARY";
    public static final String BOX_STRANGER = "STRANGER";

    public static final String STATE_NEW = "NEW";
    public static final String STATE_WAIT_PEER = "WAIT_PEER";
    public static final String STATE_WAIT_ME = "WAIT_ME";
    public static final String STATE_OPEN = "OPEN";
    public static final String STATE_BLOCKED = "BLOCKED";

    public static final String IMAGE_SUMMARY = "[图片消息]";
    public static final String RECALLED_BY_ME_SUMMARY = "你撤回了一条消息";
    public static final String RECALLED_BY_PEER_SUMMARY = "对方撤回了一条消息";
    public static final String STRANGER_FOLD_SUMMARY = "收到一条陌生人消息";

    private static final int MAX_SUMMARY_CODE_POINTS = 60;

    private DmConversationStateSupport() {
    }

    /**
     * STRANGER = unlocked_at IS NULL AND U 未关注 P AND firstSentAt(U) IS NULL AND firstSentAt(P) IS NOT NULL。
     */
    public static boolean isStranger(LocalDateTime unlockedAt,
                                     LocalDateTime myFirstSentAt,
                                     LocalDateTime peerFirstSentAt,
                                     boolean meFollowsPeer) {
        return unlockedAt == null
                && !meFollowsPeer
                && myFirstSentAt == null
                && peerFirstSentAt != null;
    }

    /** 计算展示态（BLOCKED 覆盖在底层状态上）。 */
    public static String resolveState(LocalDateTime unlockedAt,
                                      LocalDateTime myFirstSentAt,
                                      LocalDateTime peerFirstSentAt,
                                      boolean blockedEitherWay) {
        if (blockedEitherWay) {
            return STATE_BLOCKED;
        }
        if (unlockedAt != null) {
            return STATE_OPEN;
        }
        if (myFirstSentAt != null && peerFirstSentAt == null) {
            return STATE_WAIT_PEER;
        }
        if (peerFirstSentAt != null && myFirstSentAt == null) {
            return STATE_WAIT_ME;
        }
        return STATE_NEW;
    }

    /** 判断查看者是否处于「等待对方回复」限制态。 */
    public static boolean isWaitingForReply(LocalDateTime unlockedAt,
                                            LocalDateTime myFirstSentAt,
                                            LocalDateTime peerFirstSentAt) {
        return unlockedAt == null && myFirstSentAt != null && peerFirstSentAt == null;
    }

    /** 会话摘要脱敏：撤回占位 / 图片占位 / 文本安全截断（Unicode code point）。 */
    public static String buildSummary(DmMessage lastVisible, long viewerId) {
        if (lastVisible == null) {
            return null;
        }
        if (lastVisible.recalled()) {
            return lastVisible.getSenderId() != null && lastVisible.getSenderId() == viewerId
                    ? RECALLED_BY_ME_SUMMARY : RECALLED_BY_PEER_SUMMARY;
        }
        if ("IMAGE".equals(lastVisible.getMsgType())) {
            return IMAGE_SUMMARY;
        }
        String text = lastVisible.getTextBody();
        if (text == null) {
            return null;
        }
        int cpCount = text.codePointCount(0, text.length());
        if (cpCount <= MAX_SUMMARY_CODE_POINTS) {
            return text;
        }
        int endIndex = text.offsetByCodePoints(0, MAX_SUMMARY_CODE_POINTS);
        return text.substring(0, endIndex);
    }

    /** 精确获取某个用户的首次发送时间。 */
    public static LocalDateTime firstSentAtOf(long userId, long userLo,
                                              LocalDateTime loFirstSentAt, LocalDateTime hiFirstSentAt) {
        return userId == userLo ? loFirstSentAt : hiFirstSentAt;
    }
}
