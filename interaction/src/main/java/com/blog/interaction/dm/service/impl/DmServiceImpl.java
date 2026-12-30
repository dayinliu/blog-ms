package com.blog.interaction.dm.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.DmPrivateObjectDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.feign.MediaPrivateClient;
import com.blog.contract.feign.UserClient;
import com.blog.interaction.dm.dto.DmBlockItemDTO;
import com.blog.interaction.dm.dto.DmClearConversationResultDTO;
import com.blog.interaction.dm.dto.DmConversationItemDTO;
import com.blog.interaction.dm.dto.DmCursorPage;
import com.blog.interaction.dm.dto.DmImageUploadDTO;
import com.blog.interaction.dm.dto.DmMessageDTO;
import com.blog.interaction.dm.dto.DmPermissionDTO;
import com.blog.interaction.dm.dto.DmReadRequest;
import com.blog.interaction.dm.dto.DmReadResultDTO;
import com.blog.interaction.dm.dto.DmSendMessageRequest;
import com.blog.interaction.dm.dto.DmSettingDTO;
import com.blog.interaction.dm.dto.DmSettingUpdateRequest;
import com.blog.interaction.dm.dto.DmStrangerSummaryDTO;
import com.blog.interaction.dm.dto.DmTimes;
import com.blog.interaction.dm.dto.DmUnreadCountDTO;
import com.blog.interaction.dm.entity.DmConversation;
import com.blog.interaction.dm.entity.DmMedia;
import com.blog.interaction.dm.entity.DmMember;
import com.blog.interaction.dm.entity.DmMessage;
import com.blog.interaction.dm.entity.DmSetting;
import com.blog.interaction.dm.mapper.DmBlockMapper;
import com.blog.interaction.dm.mapper.DmConversationMapper;
import com.blog.interaction.dm.mapper.DmMediaMapper;
import com.blog.interaction.dm.mapper.DmMemberMapper;
import com.blog.interaction.dm.mapper.DmMessageMapper;
import com.blog.interaction.dm.mapper.DmSettingMapper;
import com.blog.interaction.dm.service.DmConversationStateSupport;
import com.blog.interaction.dm.service.DmMessageImageException;
import com.blog.interaction.dm.service.DmOutboxService;
import com.blog.interaction.dm.service.DmPermissionEvaluator;
import com.blog.interaction.dm.service.DmRateLimiter;
import com.blog.interaction.dm.service.DmService;
import com.blog.interaction.dm.service.DmUserValidator;
import com.blog.interaction.entity.UserFollow;
import com.blog.interaction.mapper.UserFollowMapper;
import com.blog.interaction.mq.InteractionEventPublisher;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 一对一私信核心服务实现（DM v1.0 §2/§4/§5/§6）。
 *
 * <p>锁顺序严格对齐 §2.5.3：
 * <ul>
 *   <li>远程用户校验（DmUserValidator）与媒体 RPC 一律在取得 DB 行锁前/外完成；</li>
 *   <li>发送：dm_conversation(lo,hi) FOR UPDATE → 接收方 dm_setting FOR SHARE → 成员行升序 → dm_media → 消息/outbox；</li>
 *   <li>拉黑/解黑：dm_conversation(lo,hi) FOR UPDATE → dm_block → 双向 user_follow 删除（MQ afterCommit）；</li>
 *   <li>阅读/删除：dm_conversation(id) FOR UPDATE → 本人 dm_member FOR UPDATE；</li>
 *   <li>撤回：dm_conversation(id) FOR UPDATE → 成员行升序 → dm_message FOR UPDATE。</li>
 * </ul></p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DmServiceImpl implements DmService {

    static final int MAX_TEXT_CODE_POINTS = 1000;
    static final int MAX_PAGE_SIZE = 100;
    static final int DEFAULT_CONVERSATION_SIZE = 20;
    static final int DEFAULT_MESSAGE_SIZE = 30;
    static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;
    static final long TEMP_MEDIA_EXPIRE_MINUTES = 30L;
    static final int MAX_DEADLOCK_RETRIES = 3;

    static final String TYPE_TEXT = "TEXT";
    static final String TYPE_IMAGE = "IMAGE";
    static final String POLICY_ALL = "ALL";
    static final Set<String> RECEIVE_POLICIES = Set.of("ALL", "FOLLOWING_ONLY", "NONE");
    static final Set<String> BOXES = Set.of(DmConversationStateSupport.BOX_PRIMARY, DmConversationStateSupport.BOX_STRANGER);
    static final Set<String> ALLOWED_IMAGE_EXT = Set.of("jpg", "jpeg", "png", "webp", "gif");
    static final Set<String> ALLOWED_IMAGE_MIME = Set.of("image/jpeg", "image/png", "image/webp", "image/gif");
    static final DateTimeFormatter DB_DATETIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private static final ObjectMapper MEDIA_ERROR_MAPPER = new ObjectMapper();

    private final DmConversationMapper conversationMapper;
    private final DmMemberMapper memberMapper;
    private final DmMessageMapper messageMapper;
    private final DmSettingMapper settingMapper;
    private final DmBlockMapper blockMapper;
    private final DmMediaMapper mediaMapper;
    private final UserFollowMapper userFollowMapper;
    private final DmUserValidator userValidator;
    private final DmPermissionEvaluator permissionEvaluator;
    private final DmRateLimiter rateLimiter;
    private final DmOutboxService outboxService;
    private final MediaPrivateClient mediaPrivateClient;
    private final UserClient userClient;
    private final InteractionEventPublisher eventPublisher;
    private final PlatformTransactionManager transactionManager;

    // ------------------------------------------------------------ 权限预览（零副作用）

    @Override
    public DmPermissionDTO previewPermission(Long peerId) {
        UserContext.UserPrincipal me = UserContext.require();
        long targetId = requireValidPeerId(peerId, me.id(), "不能给自己发送私信");
        userValidator.requireActive(me.id(), "你的账号已被封禁");
        userValidator.requireActive(targetId, "对方账号已被封禁");

        long lo = Math.min(me.id(), targetId);
        long hi = Math.max(me.id(), targetId);
        DmConversation conv = conversationMapper.selectByPair(lo, hi);
        boolean blocked = blockMapper.countEitherDirection(me.id(), targetId) > 0;
        DmSetting setting = settingMapper.selectById(targetId);
        String policy = setting == null ? POLICY_ALL : setting.getReceivePolicy();
        boolean recipientFollowsSender = isFollowing(targetId, me.id());

        DmPermissionEvaluator.Decision d = permissionEvaluator.evaluate(
                conv, me.id(), targetId, blocked, policy, recipientFollowsSender, false);
        return new DmPermissionDTO(d.canText(), d.canImage(), d.reason(), d.unlocked());
    }

    // ------------------------------------------------------------ 发送消息

    @Override
    public DmMessageDTO sendMessage(DmSendMessageRequest request) {
        UserContext.UserPrincipal me = UserContext.require();
        if (request == null) {
            throw BizException.badRequest("请求体不能为空");
        }
        if (request.hasUnknownFields()) {
            throw BizException.badRequest("不允许附加字段");
        }
        long peerId = parsePositiveId(request.getPeerId(), "peerId");
        if (peerId == me.id()) {
            throw BizException.badRequest("不能给自己发送私信");
        }
        String clientMsgId = normalizeUuid(request.getClientMsgId());
        String msgType = normalizeMsgType(request.getType());

        String normalizedText = null;
        Long mediaId = null;
        if (TYPE_TEXT.equals(msgType)) {
            if (request.getMediaId() != null) {
                throw BizException.badRequest("TEXT 消息不允许携带 mediaId");
            }
            normalizedText = validateAndNormalizeText(request.getText());
        } else {
            if (request.getText() != null) {
                throw BizException.badRequest("IMAGE 消息不允许携带 text");
            }
            mediaId = parsePositiveId(request.getMediaId(), "mediaId");
        }
        boolean isImage = TYPE_IMAGE.equals(msgType);
        byte[] digest = computeRequestDigest(peerId, msgType, normalizedText, mediaId);

        // L1 权威身份/封禁校验必须在数据库行锁前完成
        userValidator.requireActive(me.id(), "你的账号已被封禁");
        userValidator.requireActive(peerId, "对方账号已被封禁");

        // 幂等快路径（已提交请求不重复占用频控名额，已清除消息返回 40401 不回显旧内容）
        DmMessage existingFast = messageMapper.selectByClientMsgId(me.id(), clientMsgId);
        if (existingFast != null) {
            return resolveIdempotentHit(existingFast, digest, me.id());
        }

        // 在已提交幂等校验之后申请用户级频控预留
        DmRateLimiter.Reservation reservation = rateLimiter.reserve(me.id(), clientMsgId);

        final String finalText = normalizedText;
        final Long finalMediaId = mediaId;
        try {
            SendTxOutcome outcome = executeInTxWithDeadlockRetry(() ->
                    sendMessageInTx(me.id(), peerId, clientMsgId, msgType, isImage, finalText, finalMediaId, digest));
            if (outcome.idempotentHit()) {
                // 事务内命中已提交幂等记录，未产生新消息提交，统一释放一次频控预留
                rateLimiter.release(reservation);
            }
            return outcome.dto();
        } catch (DuplicateKeyException dup) {
            rateLimiter.release(reservation);
            DmMessage winner = messageMapper.selectByClientMsgId(me.id(), clientMsgId);
            if (winner != null) {
                return resolveIdempotentHit(winner, digest, me.id());
            }
            throw BizException.conflict("该图片或消息编号已被使用");
        } catch (RuntimeException e) {
            rateLimiter.release(reservation);
            throw e;
        }
    }

    private record SendTxOutcome(DmMessageDTO dto, boolean idempotentHit) {
    }

    private SendTxOutcome sendMessageInTx(long senderId, long peerId, String clientMsgId,
                                          String msgType, boolean isImage, String normalizedText,
                                          Long mediaId, byte[] digest) {
        long lo = Math.min(senderId, peerId);
        long hi = Math.max(senderId, peerId);

        // 1. 固定锁顺序头：dm_conversation(lo, hi) FOR UPDATE（缺失则 INSERT IGNORE 后重锁）
        DmConversation conv = lockOrCreateConversation(lo, hi);

        // 2. 持锁后再次核对幂等（封死并发同 UUID）
        DmMessage existing = messageMapper.selectByClientMsgId(senderId, clientMsgId);
        if (existing != null) {
            return new SendTxOutcome(resolveIdempotentHit(existing, digest, senderId), true);
        }

        // 3. 接收方隐私设置共享读 FOR SHARE（S1：缺失按 ALL，不补写默认行）
        DmSetting recipientSetting = settingMapper.selectByUserIdForShare(peerId);
        String policy = recipientSetting == null ? POLICY_ALL : recipientSetting.getReceivePolicy();

        // 4. 双向拉黑 & 接收方是否关注发送方
        boolean blocked = blockMapper.countEitherDirection(senderId, peerId) > 0;
        boolean recipientFollowsSender = isFollowing(peerId, senderId);

        // 5. 四层权限裁决
        DmPermissionEvaluator.Decision decision = permissionEvaluator.evaluate(
                conv, senderId, peerId, blocked, policy, recipientFollowsSender, isImage);
        boolean allowed = isImage ? decision.canImage() : decision.canText();
        if (!allowed) {
            throw BizException.forbidden(decision.reason() == null ? "当前无法发送消息" : decision.reason());
        }

        // 6. 确保成员行存在并按 user_id 升序加锁
        memberMapper.insertIgnoreMember(conv.getId(), lo, hi);
        memberMapper.insertIgnoreMember(conv.getId(), hi, lo);
        memberMapper.lockByConversationAsc(conv.getId());

        // 7. 若为图片消息，同库事务内锁定并原子绑定 TEMP → BOUND
        if (isImage) {
            DmMedia media = mediaMapper.lockById(mediaId);
            if (media == null || media.getUploaderId() == null || media.getUploaderId() != senderId) {
                throw BizException.notFound("图片不存在或不可用");
            }
            if (media.getPeerId() == null || media.getPeerId() != peerId) {
                throw BizException.forbidden("该图片不适用于当前接收者");
            }
            if ("BOUND".equals(media.getStatus())) {
                throw BizException.conflict("该图片已被发送使用");
            }
            int bound = mediaMapper.bindIfTempAndUnexpired(mediaId, senderId, peerId);
            if (bound != 1) {
                throw BizException.conflict("图片已过期或不可用，请重新上传");
            }
        }

        // 8. 写入消息（使用数据库同源毫秒时间）
        LocalDateTime now = currentDbTime();
        DmMessage msg = new DmMessage();
        msg.setConversationId(conv.getId());
        msg.setSenderId(senderId);
        msg.setRecipientId(peerId);
        msg.setClientMsgId(clientMsgId);
        msg.setRequestDigest(digest);
        msg.setMsgType(msgType);
        msg.setTextBody(normalizedText);
        msg.setMediaId(mediaId);
        msg.setCreatedAt(now);
        messageMapper.insert(msg);

        // 9. 更新会话首发时间/永久解锁/最后消息
        conversationMapper.recordMessageSent(conv.getId(), senderId, msg.getId(), now,
                decision.persistUnlockOnSuccess());

        // 10. 更新双方成员视角（仅当 newMessageId > cleared_up_to_id 时取消隐藏），并重算接收方未读
        memberMapper.updateLastMessageAt(conv.getId(), senderId, now);
        memberMapper.updateLastMessageAt(conv.getId(), peerId, now);
        memberMapper.unhideIfNewerThanClearMark(conv.getId(), senderId, msg.getId());
        memberMapper.unhideIfNewerThanClearMark(conv.getId(), peerId, msg.getId());
        memberMapper.recountUnread(conv.getId(), peerId);

        // 11. 事务内写入 outbox（双方各自一条单用户事件）
        outboxService.append(DmOutboxService.MESSAGE_CREATED, conv.getId(), msg.getId(), senderId);
        outboxService.append(DmOutboxService.MESSAGE_CREATED, conv.getId(), msg.getId(), peerId);

        return new SendTxOutcome(DmMessageDTO.of(msg), false);
    }

    private DmMessageDTO resolveIdempotentHit(DmMessage existing, byte[] expectedDigest, long senderId) {
        if (!Arrays.equals(existing.getRequestDigest(), expectedDigest)) {
            throw BizException.conflict("clientMsgId 已被其他请求使用");
        }
        DmMember senderMember = memberMapper.selectOneRow(existing.getConversationId(), senderId);
        if (senderMember != null && existing.getId() != null
                && existing.getId() <= safeLong(senderMember.getClearedUpToId())) {
            // DM-M-020：本人已清除消息重试返回 40401，不恢复旧内容、不新建
            throw BizException.notFound("消息不存在或已删除");
        }
        return existing.recalled()
                ? DmMessageDTO.recalledPlaceholder(existing)
                : DmMessageDTO.of(existing);
    }

    // ------------------------------------------------------------ 撤回消息

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DmMessageDTO recallMessage(Long messageId) {
        UserContext.UserPrincipal me = UserContext.require();
        if (messageId == null || messageId <= 0) {
            throw BizException.badRequest("messageId 必须为正整数");
        }
        DmMessage pre = messageMapper.selectById(messageId);
        if (pre == null || pre.getConversationId() == null) {
            throw BizException.notFound("消息不存在");
        }
        // 固定锁顺序：会话 → 成员升序 → 消息
        conversationMapper.lockById(pre.getConversationId());
        List<DmMember> members = memberMapper.lockByConversationAsc(pre.getConversationId());
        DmMember myMember = members.stream()
                .filter(m -> m.getUserId() != null && m.getUserId() == me.id())
                .findFirst().orElse(null);
        if (myMember == null) {
            throw BizException.notFound("消息不存在");
        }
        DmMessage msg = messageMapper.lockById(messageId);
        if (msg == null || (msg.getSenderId() != me.id() && msg.getRecipientId() != me.id())) {
            throw BizException.notFound("消息不存在");
        }
        if (msg.getId() <= safeLong(myMember.getClearedUpToId())) {
            throw BizException.notFound("消息不存在或已删除");
        }
        if (msg.getSenderId() != me.id()) {
            throw BizException.forbidden("只能撤回自己发送的消息");
        }
        if (msg.recalled()) {
            // 幂等重复撤回：返回原撤回时间，不重复扣未读或发事件
            return DmMessageDTO.recalledPlaceholder(msg);
        }
        int updated = messageMapper.recallWithin120Seconds(messageId, me.id());
        if (updated == 0) {
            DmMessage latest = messageMapper.lockById(messageId);
            if (latest != null && latest.recalled()) {
                return DmMessageDTO.recalledPlaceholder(latest);
            }
            throw BizException.conflict("消息发送已超过 120 秒，无法撤回");
        }
        DmMessage recalled = messageMapper.lockById(messageId);
        // 重算接收方未读（撤回未读消息扣减防负；已读消息不变；不重置首发与解锁标记）
        memberMapper.recountUnread(msg.getConversationId(), msg.getRecipientId());

        outboxService.append(DmOutboxService.MESSAGE_RECALLED, msg.getConversationId(), msg.getId(), msg.getSenderId());
        outboxService.append(DmOutboxService.MESSAGE_RECALLED, msg.getConversationId(), msg.getId(), msg.getRecipientId());
        return DmMessageDTO.recalledPlaceholder(recalled);
    }

    // ------------------------------------------------------------ 会话列表、折叠摘要与单侧删除

    @Override
    public DmCursorPage<DmConversationItemDTO> listConversations(String box, String cursor, int size) {
        UserContext.UserPrincipal me = UserContext.require();
        String normalizedBox = (box == null || box.isBlank())
                ? DmConversationStateSupport.BOX_PRIMARY
                : box.trim().toUpperCase(Locale.ROOT);
        if (!BOXES.contains(normalizedBox)) {
            throw BizException.badRequest("box 仅支持 PRIMARY 或 STRANGER");
        }
        validatePageSize(size);
        boolean stranger = DmConversationStateSupport.BOX_STRANGER.equals(normalizedBox);

        String cursorAt = null;
        Long cursorId = null;
        if (cursor != null && !cursor.isBlank()) {
            ConversationCursor parsed = decodeConversationCursor(cursor);
            if (parsed.userId() != me.id() || !parsed.box().equals(normalizedBox)) {
                throw BizException.badRequest("游标与当前用户或分组不匹配");
            }
            cursorAt = parsed.lastMessageAt();
            cursorId = parsed.conversationId();
        }

        List<Map<String, Object>> rows = memberMapper.selectInboxPage(me.id(), stranger, cursorAt, cursorId, size + 1);
        boolean hasMore = rows.size() > size;
        List<Map<String, Object>> pageRows = hasMore ? rows.subList(0, size) : rows;
        if (pageRows.isEmpty()) {
            return DmCursorPage.of(List.of(), null, false);
        }

        Set<Long> peerIds = pageRows.stream()
                .map(r -> asLong(r.get("peerId")))
                .filter(id -> id != null && id > 0)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, UserInfoDTO> peers = batchUsersLenient(peerIds);

        List<DmConversationItemDTO> items = new ArrayList<>(pageRows.size());
        for (Map<String, Object> row : pageRows) {
            long convId = asLong(row.get("conversationId"));
            long peerId = asLong(row.get("peerId"));
            long userLo = asLong(row.get("userLo"));
            LocalDateTime loFirst = asLocalDateTime(row.get("loFirstSentAt"));
            LocalDateTime hiFirst = asLocalDateTime(row.get("hiFirstSentAt"));
            LocalDateTime unlockedAt = asLocalDateTime(row.get("convUnlockedAt"));
            LocalDateTime myFirst = DmConversationStateSupport.firstSentAtOf(me.id(), userLo, loFirst, hiFirst);
            LocalDateTime peerFirst = DmConversationStateSupport.firstSentAtOf(peerId, userLo, loFirst, hiFirst);
            long clearedUpToId = safeLong(asLong(row.get("clearedUpToId")));
            boolean blocked = blockMapper.countEitherDirection(me.id(), peerId) > 0;

            DmMessage lastVisible = messageMapper.selectLastVisible(convId, clearedUpToId);
            UserInfoDTO peer = peers.get(peerId);

            DmConversationItemDTO dto = new DmConversationItemDTO();
            dto.setConversationId(convId);
            dto.setPeerId(peerId);
            dto.setPeerName(peer == null ? null : displayName(peer));
            dto.setPeerAvatar(peer == null ? null : peer.getAvatarUrl());
            dto.setBox(normalizedBox);
            dto.setState(DmConversationStateSupport.resolveState(unlockedAt, myFirst, peerFirst, blocked));
            dto.setWaitingForReply(DmConversationStateSupport.isWaitingForReply(unlockedAt, myFirst, peerFirst));
            dto.setUnlocked(unlockedAt != null);
            dto.setLastMessageId(lastVisible == null ? asLong(row.get("convLastMessageId")) : lastVisible.getId());
            dto.setLatestSummary(DmConversationStateSupport.buildSummary(lastVisible, me.id()));
            dto.setLastMessageAt(DmTimes.toOffset(asLocalDateTime(row.get("lastMessageAt"))));
            dto.setUnreadCount(safeLong(asLong(row.get("unreadCount"))));
            dto.setLastReadId(safeLong(asLong(row.get("lastReadId"))));
            dto.setClearedUpToId(clearedUpToId);
            items.add(dto);
        }

        String nextCursor = null;
        if (hasMore) {
            Map<String, Object> last = pageRows.get(pageRows.size() - 1);
            nextCursor = encodeConversationCursor(me.id(), normalizedBox,
                    formatDbDateTime(asLocalDateTime(last.get("lastMessageAt"))), asLong(last.get("conversationId")));
        }
        return DmCursorPage.of(items, nextCursor, hasMore);
    }

    @Override
    public DmStrangerSummaryDTO strangerSummary() {
        UserContext.UserPrincipal me = UserContext.require();
        List<Map<String, Object>> views = memberMapper.selectVisibleMemberViews(me.id());
        if (views == null || views.isEmpty()) {
            return new DmStrangerSummaryDTO(0L, 0L, null);
        }
        Set<Long> followingIds = viewerFollowingIds(me.id(), views.stream()
                .map(r -> asLong(r.get("peerId"))).filter(id -> id != null && id > 0).toList());
        long count = 0L;
        long unread = 0L;
        for (Map<String, Object> row : views) {
            long peerId = asLong(row.get("peerId"));
            long userLo = asLong(row.get("userLo"));
            LocalDateTime loFirst = asLocalDateTime(row.get("loFirstSentAt"));
            LocalDateTime hiFirst = asLocalDateTime(row.get("hiFirstSentAt"));
            LocalDateTime unlockedAt = asLocalDateTime(row.get("convUnlockedAt"));
            LocalDateTime myFirst = DmConversationStateSupport.firstSentAtOf(me.id(), userLo, loFirst, hiFirst);
            LocalDateTime peerFirst = DmConversationStateSupport.firstSentAtOf(peerId, userLo, loFirst, hiFirst);
            if (DmConversationStateSupport.isStranger(unlockedAt, myFirst, peerFirst, followingIds.contains(peerId))) {
                count++;
                unread += safeLong(asLong(row.get("unreadCount")));
            }
        }
        String summary = count > 0 ? DmConversationStateSupport.STRANGER_FOLD_SUMMARY : null;
        return new DmStrangerSummaryDTO(count, unread, summary);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DmClearConversationResultDTO clearConversation(Long conversationId) {
        UserContext.UserPrincipal me = UserContext.require();
        if (conversationId == null || conversationId <= 0) {
            throw BizException.notFound("会话不存在");
        }
        DmConversation conv = conversationMapper.lockById(conversationId);
        if (conv == null) {
            throw BizException.notFound("会话不存在");
        }
        DmMember member = memberMapper.lockOneRow(conversationId, me.id());
        if (member == null) {
            throw BizException.notFound("会话不存在");
        }
        long lastMessageId = safeLong(conv.getLastMessageId());
        memberMapper.clearConversation(conversationId, me.id(), lastMessageId);
        long newClearedUpTo = Math.max(safeLong(member.getClearedUpToId()), lastMessageId);

        // 仅通知删除者本人设备
        outboxService.append(DmOutboxService.CONVERSATION_CLEARED, conversationId,
                lastMessageId > 0 ? lastMessageId : null, me.id());
        return new DmClearConversationResultDTO(conversationId, newClearedUpTo, true, 0L);
    }

    // ------------------------------------------------------------ 历史、补偿与已读

    @Override
    public DmCursorPage<DmMessageDTO> listMessages(Long conversationId, Long beforeId, Long afterId, int size) {
        UserContext.UserPrincipal me = UserContext.require();
        validatePageSize(size);
        if (beforeId != null && afterId != null) {
            throw BizException.badRequest("beforeId 与 afterId 互斥，不能同时传递");
        }
        if (conversationId == null || conversationId <= 0) {
            throw BizException.notFound("会话不存在");
        }
        DmMember member = memberMapper.selectOneRow(conversationId, me.id());
        if (member == null) {
            throw BizException.notFound("会话不存在");
        }
        // 非零游标必须属于目标会话（防跨会话游标探测）
        if (beforeId != null && beforeId != 0L) {
            if (beforeId < 0L) {
                throw BizException.badRequest("beforeId 不能为负数");
            }
            verifyCursorBelongsToConversation(beforeId, conversationId);
        }
        if (afterId != null && afterId != 0L) {
            if (afterId < 0L) {
                throw BizException.badRequest("afterId 不能为负数");
            }
            verifyCursorBelongsToConversation(afterId, conversationId);
        }
        if (member.hidden()) {
            return DmCursorPage.of(List.of(), null, false);
        }
        List<DmMessage> rows;
        boolean compensation = afterId != null;
        if (compensation) {
            rows = messageMapper.selectCompensationPage(conversationId, me.id(), afterId, size + 1);
        } else {
            rows = messageMapper.selectHistoryPage(conversationId, me.id(),
                    beforeId != null && beforeId == 0L ? null : beforeId, size + 1);
        }
        boolean hasMore = rows.size() > size;
        List<DmMessage> pageRows = hasMore ? rows.subList(0, size) : rows;
        List<DmMessageDTO> list = pageRows.stream()
                .map(m -> m.recalled()
                        ? DmMessageDTO.recalledPlaceholder(m)
                        : DmMessageDTO.of(m))
                .toList();
        String nextCursor = null;
        if (hasMore && !pageRows.isEmpty()) {
            nextCursor = String.valueOf(pageRows.get(pageRows.size() - 1).getId());
        }
        return DmCursorPage.of(list, nextCursor, hasMore);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DmReadResultDTO markRead(Long conversationId, DmReadRequest request) {
        UserContext.UserPrincipal me = UserContext.require();
        if (request == null || request.getLastReadId() == null || request.getLastReadId().isBlank()) {
            throw BizException.badRequest("lastReadId 不能为空");
        }
        if (request.hasUnknownFields()) {
            throw BizException.badRequest("不允许附加字段");
        }
        long targetReadId = parseNonNegativeId(request.getLastReadId(), "lastReadId");
        if (conversationId == null || conversationId <= 0) {
            throw BizException.notFound("会话不存在");
        }
        DmConversation conv = conversationMapper.lockById(conversationId);
        if (conv == null) {
            throw BizException.notFound("会话不存在");
        }
        DmMember member = memberMapper.lockOneRow(conversationId, me.id());
        if (member == null) {
            throw BizException.notFound("会话不存在");
        }
        if (targetReadId > 0L) {
            verifyCursorBelongsToConversation(targetReadId, conversationId);
        }
        long effective = Math.max(safeLong(member.getLastReadId()), targetReadId);
        memberMapper.markReadAndRecount(conversationId, me.id(), effective);
        DmMember updated = memberMapper.selectOneRow(conversationId, me.id());
        long finalReadId = updated == null ? effective : safeLong(updated.getLastReadId());
        long finalUnread = updated == null ? 0L : safeLong(updated.getUnreadCount());

        // 仅同步给阅读者本人设备，不向对方发送已读回执
        outboxService.append(DmOutboxService.READ_UPDATED, conversationId, finalReadId > 0 ? finalReadId : null, me.id());
        return new DmReadResultDTO(finalReadId, finalUnread);
    }

    @Override
    public DmUnreadCountDTO unreadCount() {
        UserContext.UserPrincipal me = UserContext.require();
        List<Map<String, Object>> views = memberMapper.selectVisibleMemberViews(me.id());
        if (views == null || views.isEmpty()) {
            return new DmUnreadCountDTO(0L, 0L, 0L);
        }
        Set<Long> followingIds = viewerFollowingIds(me.id(), views.stream()
                .map(r -> asLong(r.get("peerId"))).filter(id -> id != null && id > 0).toList());
        long primary = 0L;
        long stranger = 0L;
        for (Map<String, Object> row : views) {
            long peerId = asLong(row.get("peerId"));
            long userLo = asLong(row.get("userLo"));
            LocalDateTime loFirst = asLocalDateTime(row.get("loFirstSentAt"));
            LocalDateTime hiFirst = asLocalDateTime(row.get("hiFirstSentAt"));
            LocalDateTime unlockedAt = asLocalDateTime(row.get("convUnlockedAt"));
            LocalDateTime myFirst = DmConversationStateSupport.firstSentAtOf(me.id(), userLo, loFirst, hiFirst);
            LocalDateTime peerFirst = DmConversationStateSupport.firstSentAtOf(peerId, userLo, loFirst, hiFirst);
            long u = safeLong(asLong(row.get("unreadCount")));
            if (DmConversationStateSupport.isStranger(unlockedAt, myFirst, peerFirst, followingIds.contains(peerId))) {
                stranger += u;
            } else {
                primary += u;
            }
        }
        return new DmUnreadCountDTO(primary + stranger, primary, stranger);
    }

    // ------------------------------------------------------------ 隐私设置

    @Override
    public DmSettingDTO getSettings() {
        UserContext.UserPrincipal me = UserContext.require();
        DmSetting setting = settingMapper.selectById(me.id());
        return new DmSettingDTO(setting == null ? POLICY_ALL : setting.getReceivePolicy());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DmSettingDTO updateSettings(DmSettingUpdateRequest request) {
        UserContext.UserPrincipal me = UserContext.require();
        if (request == null || request.getReceivePolicy() == null) {
            throw BizException.badRequest("receivePolicy 不能为空");
        }
        if (request.hasUnknownFields()) {
            throw BizException.badRequest("不允许附加字段");
        }
        String policy = request.getReceivePolicy().trim().toUpperCase(Locale.ROOT);
        if (!RECEIVE_POLICIES.contains(policy)) {
            throw BizException.badRequest("receivePolicy 仅支持 ALL/FOLLOWING_ONLY/NONE");
        }
        // 隐私设置更新仅 UPSERT 本人设置行，不获取会话锁（S1）
        settingMapper.upsertPolicy(me.id(), policy);
        return new DmSettingDTO(policy);
    }

    // ------------------------------------------------------------ 黑名单

    @Override
    public DmCursorPage<DmBlockItemDTO> listBlocks(String cursor, int size) {
        UserContext.UserPrincipal me = UserContext.require();
        validatePageSize(size);
        String cursorAt = null;
        Long cursorId = null;
        if (cursor != null && !cursor.isBlank()) {
            BlockCursor parsed = decodeBlockCursor(cursor);
            if (parsed.userId() != me.id()) {
                throw BizException.badRequest("游标与当前用户不匹配");
            }
            cursorAt = parsed.createdAt();
            cursorId = parsed.blockedId();
        }
        List<Map<String, Object>> rows = blockMapper.selectBlockedPage(me.id(), cursorAt, cursorId, size + 1);
        boolean hasMore = rows.size() > size;
        List<Map<String, Object>> pageRows = hasMore ? rows.subList(0, size) : rows;
        if (pageRows.isEmpty()) {
            return DmCursorPage.of(List.of(), null, false);
        }
        Set<Long> blockedIds = pageRows.stream().map(r -> asLong(r.get("blockedId")))
                .filter(id -> id != null && id > 0).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, UserInfoDTO> users = batchUsersLenient(blockedIds);
        List<DmBlockItemDTO> items = new ArrayList<>(pageRows.size());
        for (Map<String, Object> row : pageRows) {
            long blockedId = asLong(row.get("blockedId"));
            UserInfoDTO u = users.get(blockedId);
            items.add(new DmBlockItemDTO(
                    blockedId,
                    u == null ? null : displayName(u),
                    u == null ? null : u.getAvatarUrl(),
                    DmTimes.toOffset(asLocalDateTime(row.get("createdAt")))));
        }
        String nextCursor = null;
        if (hasMore) {
            Map<String, Object> last = pageRows.get(pageRows.size() - 1);
            nextCursor = encodeBlockCursor(me.id(),
                    formatDbDateTime(asLocalDateTime(last.get("createdAt"))), asLong(last.get("blockedId")));
        }
        return DmCursorPage.of(items, nextCursor, hasMore);
    }

    @Override
    public void block(Long peerId) {
        UserContext.UserPrincipal me = UserContext.require();
        long targetId = requireValidPeerId(peerId, me.id(), "不能拉黑自己");
        // 用户校验必须在关系锁外完成
        userValidator.requireActive(me.id(), "你的账号已被封禁");
        userValidator.requireActive(targetId, "对方账号已被封禁");

        long lo = Math.min(me.id(), targetId);
        long hi = Math.max(me.id(), targetId);
        executeInTxWithDeadlockRetry(() -> {
            DmConversation conv = lockOrCreateConversation(lo, hi);
            blockMapper.insertIgnore(me.id(), targetId);

            // 同事务删除双向关注，仅对实际删除的关系在 afterCommit 发布 UNFOLLOWED MQ 事件
            int deletedMeToPeer = userFollowMapper.delete(new LambdaQueryWrapper<UserFollow>()
                    .eq(UserFollow::getFollowerId, me.id())
                    .eq(UserFollow::getFollowingId, targetId));
            int deletedPeerToMe = userFollowMapper.delete(new LambdaQueryWrapper<UserFollow>()
                    .eq(UserFollow::getFollowerId, targetId)
                    .eq(UserFollow::getFollowingId, me.id()));

            List<InteractionEvent> unfollowEvents = new ArrayList<>();
            LocalDateTime now = LocalDateTime.now();
            if (deletedMeToPeer > 0) {
                unfollowEvents.add(new InteractionEvent(InteractionEvent.Action.UNFOLLOWED,
                        me.id(), me.username(), targetId, null, null, null, now));
            }
            if (deletedPeerToMe > 0) {
                unfollowEvents.add(new InteractionEvent(InteractionEvent.Action.UNFOLLOWED,
                        targetId, null, me.id(), null, null, null, now));
            }
            if (!unfollowEvents.isEmpty()) {
                publishAfterCommit(unfollowEvents);
            }
            outboxService.append(DmOutboxService.PERMISSION_CHANGED, conv.getId(), null, me.id());
            outboxService.append(DmOutboxService.PERMISSION_CHANGED, conv.getId(), null, targetId);
            return null;
        });
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void unblock(Long peerId) {
        UserContext.UserPrincipal me = UserContext.require();
        long targetId = requireValidPeerId(peerId, me.id(), "不能对自己执行解黑");
        long lo = Math.min(me.id(), targetId);
        long hi = Math.max(me.id(), targetId);
        DmConversation conv = conversationMapper.lockByPair(lo, hi);
        int deleted = blockMapper.delete(new LambdaQueryWrapper<com.blog.interaction.dm.entity.DmBlock>()
                .eq(com.blog.interaction.dm.entity.DmBlock::getBlockerId, me.id())
                .eq(com.blog.interaction.dm.entity.DmBlock::getBlockedId, targetId));
        // 解黑绝不恢复历史关注、不重置首发额度与解锁状态
        if (deleted > 0 && conv != null) {
            outboxService.append(DmOutboxService.PERMISSION_CHANGED, conv.getId(), null, me.id());
            outboxService.append(DmOutboxService.PERMISSION_CHANGED, conv.getId(), null, targetId);
        }
    }

    // ------------------------------------------------------------ 私信图片上传与受控读取

    @Override
    public DmImageUploadDTO uploadImage(MultipartFile file, Long peerId) {
        UserContext.UserPrincipal me = UserContext.require();
        long targetId = requireValidPeerId(peerId, me.id(), "不能给自己发送图片");
        if (file == null || file.isEmpty()) {
            throw BizException.badRequest("上传文件不能为空");
        }
        if (file.getSize() > MAX_IMAGE_BYTES) {
            throw BizException.badRequest("文件大小不能超过 5MB");
        }
        String originalName = file.getOriginalFilename();
        String ext = extension(originalName);
        if (ext == null || !ALLOWED_IMAGE_EXT.contains(ext)) {
            throw BizException.badRequest("仅支持 jpg/jpeg/png/webp/gif 格式图片");
        }
        String mime = file.getContentType() == null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        if (!ALLOWED_IMAGE_MIME.contains(mime)) {
            throw BizException.badRequest("Content-Type 仅允许 image/jpeg、image/png、image/webp、image/gif");
        }

        // 先验 L1~L4 图片发送权限（零副作用：不消费额度、不产生永久解锁）
        userValidator.requireActive(me.id(), "你的账号已被封禁");
        userValidator.requireActive(targetId, "对方账号已被封禁");
        long lo = Math.min(me.id(), targetId);
        long hi = Math.max(me.id(), targetId);
        DmConversation conv = conversationMapper.selectByPair(lo, hi);
        boolean blocked = blockMapper.countEitherDirection(me.id(), targetId) > 0;
        DmSetting setting = settingMapper.selectById(targetId);
        String policy = setting == null ? POLICY_ALL : setting.getReceivePolicy();
        boolean recipientFollowsSender = isFollowing(targetId, me.id());
        DmPermissionEvaluator.Decision d = permissionEvaluator.evaluate(
                conv, me.id(), targetId, blocked, policy, recipientFollowsSender, true);
        if (!d.canImage()) {
            throw BizException.forbidden(d.reason() == null ? "当前不允许发送图片" : d.reason());
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception e) {
            throw BizException.badRequest("读取上传文件失败");
        }
        // 调 media-service 内部接口写私有桶（锁外执行）
        Result<DmPrivateObjectDTO> uploadResp;
        try {
            uploadResp = mediaPrivateClient.upload(bytes, originalName, mime);
        } catch (FeignException.BadRequest e) {
            String msg = extractBadRequestMessage(e.contentUTF8(), "图片内容不合法");
            log.warn("media-service 私有上传校验拒绝 uid={} peerId={}: {}", me.id(), targetId, msg);
            throw BizException.badRequest(msg);
        } catch (Exception e) {
            log.error("调用 media-service 私有上传失败 uid={} peerId={}: {}", me.id(), targetId, e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "图片上传服务暂不可用，请稍后重试");
        }
        if (uploadResp == null) {
            throw new BizException(ErrorCode.SERVER_ERROR, "图片上传服务响应异常");
        }
        if (uploadResp.getCode() != Result.OK || uploadResp.getData() == null) {
            throw new BizException(uploadResp.getCode() == 0 ? ErrorCode.SERVER_ERROR : uploadResp.getCode(),
                    uploadResp.getMessage() == null ? "图片上传失败" : uploadResp.getMessage());
        }
        DmPrivateObjectDTO obj = uploadResp.getData();

        // 落 interaction_db.dm_media（TEMP，30 分钟过期）；失败尽力补偿删除私有对象
        LocalDateTime now = currentDbTime();
        LocalDateTime expiresAt = now.plusMinutes(TEMP_MEDIA_EXPIRE_MINUTES);
        DmMedia media = new DmMedia();
        media.setObjectKey(obj.getObjectKey());
        media.setUploaderId(me.id());
        media.setPeerId(targetId);
        media.setContentType(obj.getContentType());
        media.setSizeBytes(obj.getSize());
        media.setStatus("TEMP");
        media.setExpiresAt(expiresAt);
        media.setCreatedAt(now);
        try {
            mediaMapper.insert(media);
        } catch (RuntimeException dbEx) {
            try {
                Result<Void> delResp = mediaPrivateClient.delete(obj.getObjectKey());
                if (delResp == null || delResp.getCode() != Result.OK) {
                    log.error("dm_media 落库失败且补偿删除私有对象返回失败 objectKey={} code={}",
                            obj.getObjectKey(), delResp == null ? "null" : delResp.getCode());
                }
            } catch (Exception cleanupEx) {
                // 记录可追踪孤儿标识（不含用户正文或凭据）
                log.error("dm_media 落库失败且补偿删除私有对象失败 objectKey={}: {}",
                        obj.getObjectKey(), cleanupEx.getMessage());
            }
            throw dbEx;
        }
        return new DmImageUploadDTO(media.getId(), DmTimes.toOffset(expiresAt));
    }

    @Override
    public ImagePayload readMessageImage(Long messageId) {
        UserContext.UserPrincipal me = UserContext.get();
        if (me == null) {
            throw new DmMessageImageException(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "请先登录");
        }
        // 核验当前用户未被封禁（封禁返回 HTTP 403 / 40301）
        try {
            userValidator.requireActive(me.id(), "账号已被封禁");
        } catch (BizException e) {
            if (e.getCode() == ErrorCode.FORBIDDEN) {
                throw new DmMessageImageException(HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, e.getMessage());
            }
            if (e.getCode() == ErrorCode.NOT_FOUND) {
                throw new DmMessageImageException(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, "登录已失效");
            }
            throw new DmMessageImageException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR, "鉴权状态暂不可用");
        }
        if (messageId == null || messageId <= 0) {
            throw new DmMessageImageException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "图片不可用");
        }
        DmMessage msg = messageMapper.selectById(messageId);
        if (msg == null || (msg.getSenderId() != me.id() && msg.getRecipientId() != me.id())) {
            throw new DmMessageImageException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "图片不可用");
        }
        DmMember member = memberMapper.selectOneRow(msg.getConversationId(), me.id());
        if (member == null || member.hidden() || msg.getId() <= safeLong(member.getClearedUpToId())) {
            throw new DmMessageImageException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "图片不可用");
        }
        if (msg.recalled() || !TYPE_IMAGE.equals(msg.getMsgType()) || msg.getMediaId() == null) {
            throw new DmMessageImageException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "图片不可用");
        }
        DmMedia media = mediaMapper.selectById(msg.getMediaId());
        if (media == null || !"BOUND".equals(media.getStatus())
                || media.getUploaderId() == null || !media.getUploaderId().equals(msg.getSenderId())
                || media.getPeerId() == null || !media.getPeerId().equals(msg.getRecipientId())) {
            throw new DmMessageImageException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "图片不可用");
        }
        try {
            ResponseEntity<byte[]> resp = mediaPrivateClient.download(media.getObjectKey());
            if (resp == null) {
                throw new DmMessageImageException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR, "私有存储暂不可用");
            }
            if (HttpStatus.NOT_FOUND.equals(resp.getStatusCode())) {
                throw new DmMessageImageException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "图片不可用");
            }
            if (!HttpStatus.OK.equals(resp.getStatusCode())) {
                throw new DmMessageImageException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR, "私有存储暂不可用");
            }
            MediaType respType = resp.getHeaders().getContentType();
            String respMime = respType == null ? "" : (respType.getType() + "/" + respType.getSubtype()).toLowerCase(Locale.ROOT);
            if (!ALLOWED_IMAGE_MIME.contains(respMime)) {
                log.error("私有存储返回非允许图片 MIME messageId={} mime={}", messageId, respMime);
                throw new DmMessageImageException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR, "私有存储响应类型异常");
            }
            byte[] bytes = resp.getBody();
            if (bytes == null || bytes.length == 0) {
                throw new DmMessageImageException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "图片不可用");
            }
            return new ImagePayload(bytes, respMime);
        } catch (DmMessageImageException e) {
            throw e;
        } catch (FeignException.NotFound e) {
            throw new DmMessageImageException(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, "图片不可用");
        } catch (Exception e) {
            log.error("读取私有图片失败 messageId={}: {}", messageId, e.getMessage());
            throw new DmMessageImageException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVER_ERROR, "私有存储暂不可用");
        }
    }

    // ------------------------------------------------------------ 内部工具

    private DmConversation lockOrCreateConversation(long lo, long hi) {
        DmConversation conv = conversationMapper.lockByPair(lo, hi);
        if (conv == null) {
            conversationMapper.insertIgnore(lo, hi);
            conv = conversationMapper.lockByPair(lo, hi);
        }
        if (conv == null) {
            throw new BizException(ErrorCode.SERVER_ERROR, "会话初始化失败，请稍后重试");
        }
        return conv;
    }

    private <T> T executeInTxWithDeadlockRetry(Supplier<T> work) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        RuntimeException last = null;
        for (int attempt = 1; attempt <= MAX_DEADLOCK_RETRIES; attempt++) {
            try {
                return tx.execute(status -> work.get());
            } catch (DeadlockLoserDataAccessException | CannotAcquireLockException e) {
                last = e;
                log.warn("DM 事务锁竞争重试 attempt={}/{}", attempt, MAX_DEADLOCK_RETRIES);
            }
        }
        throw last == null ? new BizException(ErrorCode.SERVER_ERROR, "系统繁忙，请稍后重试") : last;
    }

    private void publishAfterCommit(List<InteractionEvent> events) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    for (InteractionEvent event : events) {
                        try {
                            eventPublisher.publish(event);
                        } catch (Exception e) {
                            log.error("DM 拉黑解关 MQ afterCommit 投递失败: {}", e.getMessage());
                        }
                    }
                }
            });
        } else {
            for (InteractionEvent event : events) {
                eventPublisher.publish(event);
            }
        }
    }

    private void verifyCursorBelongsToConversation(long messageId, long conversationId) {
        DmMessage cursorMsg = messageMapper.selectById(messageId);
        if (cursorMsg == null || cursorMsg.getConversationId() == null || cursorMsg.getConversationId() != conversationId) {
            throw BizException.badRequest("游标不属于当前会话");
        }
    }

    private LocalDateTime currentDbTime() {
        LocalDateTime dbNow = conversationMapper.currentDbTime();
        return dbNow != null ? dbNow : LocalDateTime.now();
    }

    private boolean isFollowing(long followerId, long followingId) {
        Long cnt = userFollowMapper.selectCount(new LambdaQueryWrapper<UserFollow>()
                .eq(UserFollow::getFollowerId, followerId)
                .eq(UserFollow::getFollowingId, followingId));
        return cnt != null && cnt > 0;
    }

    private Set<Long> viewerFollowingIds(long viewerId, Collection<Long> targetUserIds) {
        if (targetUserIds == null || targetUserIds.isEmpty()) {
            return Set.of();
        }
        return userFollowMapper.selectList(new LambdaQueryWrapper<UserFollow>()
                        .eq(UserFollow::getFollowerId, viewerId)
                        .in(UserFollow::getFollowingId, targetUserIds)
                        .select(UserFollow::getFollowingId))
                .stream().map(UserFollow::getFollowingId).collect(Collectors.toSet());
    }

    private Map<Long, UserInfoDTO> batchUsersLenient(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        try {
            Result<Map<Long, UserInfoDTO>> resp = userClient.batchGetByIds(new ArrayList<>(ids));
            if (resp == null || resp.getCode() != Result.OK || resp.getData() == null) {
                return Map.of();
            }
            return resp.getData();
        } catch (Exception e) {
            log.warn("DM 批量回填用户信息失败: {}", e.getMessage());
            return Map.of();
        }
    }

    private static String displayName(UserInfoDTO user) {
        return (user.getNickname() != null && !user.getNickname().isBlank())
                ? user.getNickname() : user.getUsername();
    }

    private static long requireValidPeerId(Long peerId, long currentUserId, String selfMessage) {
        if (peerId == null || peerId <= 0) {
            throw BizException.badRequest("peerId 必须为正整数");
        }
        if (peerId == currentUserId) {
            throw BizException.badRequest(selfMessage);
        }
        return peerId;
    }

    private static long parsePositiveId(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw BizException.badRequest(fieldName + " 不能为空");
        }
        try {
            long val = Long.parseLong(raw.trim());
            if (val <= 0) {
                throw BizException.badRequest(fieldName + " 必须为正整数");
            }
            return val;
        } catch (NumberFormatException e) {
            throw BizException.badRequest(fieldName + " 格式非法");
        }
    }

    private static long parseNonNegativeId(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw BizException.badRequest(fieldName + " 不能为空");
        }
        try {
            long val = Long.parseLong(raw.trim());
            if (val < 0) {
                throw BizException.badRequest(fieldName + " 不能为负数");
            }
            return val;
        } catch (NumberFormatException e) {
            throw BizException.badRequest(fieldName + " 格式非法");
        }
    }

    private static void validatePageSize(int size) {
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw BizException.badRequest("size 必须在 1 到 100 之间");
        }
    }

    static String normalizeUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            throw BizException.badRequest("clientMsgId 不能为空");
        }
        try {
            return UUID.fromString(raw.trim()).toString().toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            throw BizException.badRequest("clientMsgId 必须为合法 UUID");
        }
    }

    static String normalizeMsgType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw BizException.badRequest("type 不能为空");
        }
        String t = raw.trim().toUpperCase(Locale.ROOT);
        if (!TYPE_TEXT.equals(t) && !TYPE_IMAGE.equals(t)) {
            throw BizException.badRequest("type 仅支持 TEXT 或 IMAGE");
        }
        return t;
    }

    /** 文本规范化与校验：统一换行为 LF，拒空白/NUL/非法控制字符，按 code point 限 1..1000。 */
    static String validateAndNormalizeText(String raw) {
        if (raw == null) {
            throw BizException.badRequest("文本内容不能为空");
        }
        String normalized = raw.replace("\r\n", "\n").replace("\r", "\n");
        if (normalized.isBlank()) {
            throw BizException.badRequest("文本内容不能为空白");
        }
        int len = normalized.length();
        for (int i = 0; i < len; ) {
            int cp = normalized.codePointAt(i);
            if (cp == 0 || cp == 0x7F || (cp < 0x20 && cp != '\n' && cp != '\t')) {
                throw BizException.badRequest("文本包含非法控制字符");
            }
            i += Character.charCount(cp);
        }
        int cpCount = normalized.codePointCount(0, len);
        if (cpCount < 1 || cpCount > MAX_TEXT_CODE_POINTS) {
            throw BizException.badRequest("文本长度需在 1 到 1000 字符之间");
        }
        return normalized;
    }

    /** 无歧义长度前缀 SHA-256 摘要，覆盖接收者、类型、规范化正文或私信媒体 ID。 */
    static byte[] computeRequestDigest(long recipientId, String type, String normalizedText, Long mediaId) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String payload = "v1\nrecipient=" + recipientId
                    + "\ntype=" + type
                    + "\ntextLen=" + (normalizedText == null ? -1 : normalizedText.getBytes(StandardCharsets.UTF_8).length)
                    + "\ntext=" + (normalizedText == null ? "" : normalizedText)
                    + "\nmediaId=" + (mediaId == null ? "" : mediaId);
            return md.digest(payload.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static String extractBadRequestMessage(String body, String fallback) {
        if (body == null || body.isBlank()) {
            return fallback;
        }
        try {
            JsonNode root = MEDIA_ERROR_MAPPER.readTree(body);
            String msg = root.path("message").asText(null);
            return (msg == null || msg.isBlank()) ? fallback : msg.trim();
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private static String extension(String filename) {
        if (filename == null) {
            return null;
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return null;
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static long safeLong(Long v) {
        return v == null ? 0L : v;
    }

    private static Long asLong(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LocalDateTime asLocalDateTime(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof LocalDateTime ldt) {
            return ldt;
        }
        if (v instanceof Timestamp ts) {
            return ts.toLocalDateTime();
        }
        return LocalDateTime.parse(String.valueOf(v).replace(' ', 'T'));
    }

    private static String formatDbDateTime(LocalDateTime dt) {
        return dt == null ? null : dt.format(DB_DATETIME_FORMAT);
    }

    private record ConversationCursor(long userId, String box, String lastMessageAt, long conversationId) {
    }

    private record BlockCursor(long userId, String createdAt, long blockedId) {
    }

    private static String encodeConversationCursor(long userId, String box, String lastMessageAt, long conversationId) {
        String raw = userId + "|" + box + "|" + lastMessageAt + "|" + conversationId;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static ConversationCursor decodeConversationCursor(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = raw.split("\\|", 4);
            if (parts.length != 4) {
                throw new IllegalArgumentException();
            }
            LocalDateTime.parse(parts[2], DB_DATETIME_FORMAT);
            return new ConversationCursor(Long.parseLong(parts[0]), parts[1], parts[2], Long.parseLong(parts[3]));
        } catch (Exception e) {
            throw BizException.badRequest("游标格式非法");
        }
    }

    private static String encodeBlockCursor(long userId, String createdAt, long blockedId) {
        String raw = userId + "|" + createdAt + "|" + blockedId;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static BlockCursor decodeBlockCursor(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = raw.split("\\|", 3);
            if (parts.length != 3) {
                throw new IllegalArgumentException();
            }
            LocalDateTime.parse(parts[1], DB_DATETIME_FORMAT);
            return new BlockCursor(Long.parseLong(parts[0]), parts[1], Long.parseLong(parts[2]));
        } catch (Exception e) {
            throw BizException.badRequest("游标格式非法");
        }
    }
}
