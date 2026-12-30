package com.blog.interaction.dm.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.DmPrivateObjectDTO;
import com.blog.contract.dto.UserInfoDTO;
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
import com.blog.interaction.dm.dto.DmUnreadCountDTO;
import com.blog.interaction.dm.entity.DmBlock;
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
import com.blog.interaction.dm.service.DmMessageImageException;
import com.blog.interaction.dm.service.DmOutboxService;
import com.blog.interaction.dm.service.DmPermissionEvaluator;
import com.blog.interaction.dm.service.DmRateLimiter;
import com.blog.interaction.dm.service.DmService;
import com.blog.interaction.dm.service.DmUserValidator;
import com.blog.interaction.entity.UserFollow;
import com.blog.interaction.mapper.UserFollowMapper;
import com.blog.interaction.mq.InteractionEventPublisher;
import feign.FeignException;
import feign.Request;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** DmServiceImpl 核心业务全路径 Mockito 单测。 */
@ExtendWith(MockitoExtension.class)
class DmServiceImplTest {

    private static final long A = 101L;
    private static final long B = 102L;
    private static final long C = 103L;
    private static final String UUID_1 = "c402046a-3bde-47f1-a430-e19bf19b1ec3";

    @Mock private DmConversationMapper conversationMapper;
    @Mock private DmMemberMapper memberMapper;
    @Mock private DmMessageMapper messageMapper;
    @Mock private DmSettingMapper settingMapper;
    @Mock private DmBlockMapper blockMapper;
    @Mock private DmMediaMapper mediaMapper;
    @Mock private UserFollowMapper userFollowMapper;
    @Mock private DmUserValidator userValidator;
    @Mock private DmRateLimiter rateLimiter;
    @Mock private DmOutboxService outboxService;
    @Mock private MediaPrivateClient mediaPrivateClient;
    @Mock private UserClient userClient;
    @Mock private InteractionEventPublisher eventPublisher;
    @Mock private PlatformTransactionManager txManager;

    private DmServiceImpl service;

    @BeforeAll
    static void initMybatisMeta() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, DmBlock.class);
        TableInfoHelper.initTableInfo(assistant, DmConversation.class);
        TableInfoHelper.initTableInfo(assistant, DmMedia.class);
        TableInfoHelper.initTableInfo(assistant, DmMember.class);
        TableInfoHelper.initTableInfo(assistant, DmMessage.class);
        TableInfoHelper.initTableInfo(assistant, DmSetting.class);
        TableInfoHelper.initTableInfo(assistant, UserFollow.class);
    }

    @BeforeEach
    void setUp() {
        service = new DmServiceImpl(
                conversationMapper, memberMapper, messageMapper, settingMapper,
                blockMapper, mediaMapper, userFollowMapper, userValidator,
                new DmPermissionEvaluator(), rateLimiter, outboxService,
                mediaPrivateClient, userClient, eventPublisher, txManager);
        UserContext.set(new UserContext.UserPrincipal(A, "userA", "USER"));
        lenient().when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        lenient().when(userValidator.requireActive(anyLong(), anyString())).thenReturn(activeUser(B));
        lenient().when(conversationMapper.currentDbTime()).thenReturn(LocalDateTime.of(2026, 12, 30, 13, 0, 0));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    private static UserInfoDTO activeUser(long id) {
        UserInfoDTO u = new UserInfoDTO();
        u.setId(id);
        u.setUsername("u" + id);
        u.setStatus("ACTIVE");
        return u;
    }

    private static DmConversation conv(long id, LocalDateTime loFirst, LocalDateTime hiFirst, LocalDateTime unlocked) {
        DmConversation c = new DmConversation();
        c.setId(id);
        c.setUserLo(A);
        c.setUserHi(B);
        c.setLoFirstSentAt(loFirst);
        c.setHiFirstSentAt(hiFirst);
        c.setUnlockedAt(unlocked);
        return c;
    }

    private static DmSendMessageRequest textReq(String peerId, String uuid, String text) {
        DmSendMessageRequest r = new DmSendMessageRequest();
        r.setPeerId(peerId);
        r.setClientMsgId(uuid);
        r.setType("TEXT");
        r.setText(text);
        return r;
    }

    @Test
    void textValidationHandlesLfEmojiAndRejectsBlankNulControlAndTooLong() {
        assertThat(DmServiceImpl.validateAndNormalizeText("a\r\nb\rc")).isEqualTo("a\nb\nc");
        assertThat(DmServiceImpl.validateAndNormalizeText("😀".repeat(1000))).hasSize(2000);
        assertThatThrownBy(() -> DmServiceImpl.validateAndNormalizeText("😀".repeat(1001)))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> DmServiceImpl.validateAndNormalizeText("   \n  "))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> DmServiceImpl.validateAndNormalizeText("hi\u0000there"))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void previewPermissionHasZeroSideEffects() {
        when(conversationMapper.selectByPair(A, B)).thenReturn(null);
        when(blockMapper.countEitherDirection(A, B)).thenReturn(0L);
        when(settingMapper.selectById(B)).thenReturn(null);
        when(userFollowMapper.selectCount(any())).thenReturn(0L);

        DmPermissionDTO perm = service.previewPermission(B);
        assertThat(perm.isCanText()).isTrue();
        assertThat(perm.isCanImage()).isFalse();
        assertThat(perm.isUnlocked()).isFalse();
        verify(conversationMapper, never()).insertIgnore(anyLong(), anyLong());
        verify(settingMapper, never()).upsertPolicy(anyLong(), anyString());
    }

    @Test
    void sendMessageCreatesFirstTextUpdatesMembersAndAppendsOutbox() {
        DmConversation c = conv(501L, null, null, null);
        org.mockito.Mockito.doReturn(c).when(conversationMapper).lockByPair(A, B);
        when(messageMapper.selectByClientMsgId(A, UUID_1)).thenReturn(null);
        when(rateLimiter.reserve(A, UUID_1)).thenReturn(new DmRateLimiter.Reservation("dm:rate:101", "m1"));
        when(settingMapper.selectByUserIdForShare(B)).thenReturn(null);
        when(blockMapper.countEitherDirection(A, B)).thenReturn(0L);
        when(userFollowMapper.selectCount(any())).thenReturn(0L);
        when(messageMapper.insert(any(DmMessage.class))).thenAnswer(inv -> {
            DmMessage m = inv.getArgument(0);
            m.setId(3001L);
            return 1;
        });

        DmMessageDTO dto = service.sendMessage(textReq("102", UUID_1.toUpperCase(), "你好\r\n世界"));
        assertThat(dto.getId()).isEqualTo(3001L);
        assertThat(dto.getText()).isEqualTo("你好\n世界");
        assertThat(dto.getClientMsgId()).isEqualTo(UUID_1);
        verify(conversationMapper).recordMessageSent(eq(501L), eq(A), eq(3001L), any(), eq(false));
        verify(memberMapper).recountUnread(501L, B);
        verify(outboxService).append(DmOutboxService.MESSAGE_CREATED, 501L, 3001L, A);
        verify(outboxService).append(DmOutboxService.MESSAGE_CREATED, 501L, 3001L, B);
    }

    @Test
    void sendMessageIdempotencyHandlesMatchMismatchAndCleared() {
        byte[] digest = DmServiceImpl.computeRequestDigest(B, "TEXT", "hello", null);
        DmMessage existing = new DmMessage();
        existing.setId(3001L);
        existing.setConversationId(501L);
        existing.setSenderId(A);
        existing.setRecipientId(B);
        existing.setClientMsgId(UUID_1);
        existing.setRequestDigest(digest);
        existing.setMsgType("TEXT");
        existing.setTextBody("hello");
        when(messageMapper.selectByClientMsgId(A, UUID_1)).thenReturn(existing);

        // 命中幂等不占频控
        DmMember visible = new DmMember();
        visible.setClearedUpToId(0L);
        when(memberMapper.selectOneRow(501L, A)).thenReturn(visible);
        DmMessageDTO hit = service.sendMessage(textReq("102", UUID_1, "hello"));
        assertThat(hit.getId()).isEqualTo(3001L);
        verifyNoInteractions(rateLimiter);

        // 摘要冲突 -> 40901
        assertThatThrownBy(() -> service.sendMessage(textReq("102", UUID_1, "different")))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.CONFLICT);

        // 本人已清除 -> 40401
        DmMember cleared = new DmMember();
        cleared.setClearedUpToId(3001L);
        when(memberMapper.selectOneRow(501L, A)).thenReturn(cleared);
        assertThatThrownBy(() -> service.sendMessage(textReq("102", UUID_1, "hello")))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void sendMessageRejectsUnknownFieldsMutualExclusionAndSelfSend() {
        DmSendMessageRequest unknown = textReq("102", UUID_1, "hi");
        unknown.captureUnknown("senderId", "999");
        assertThatThrownBy(() -> service.sendMessage(unknown))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);

        DmSendMessageRequest mixed = textReq("102", UUID_1, "hi");
        mixed.setMediaId("9001");
        assertThatThrownBy(() -> service.sendMessage(mixed))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);

        assertThatThrownBy(() -> service.sendMessage(textReq("101", UUID_1, "hi")))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void sendImageChecksOwnershipPeerBoundAndExpired() {
        DmConversation open = conv(501L, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now());
        when(conversationMapper.lockByPair(A, B)).thenReturn(open);
        when(settingMapper.selectByUserIdForShare(B)).thenReturn(null);
        when(blockMapper.countEitherDirection(A, B)).thenReturn(0L);
        DmRateLimiter.Reservation r = new DmRateLimiter.Reservation("dm:rate:101", "m1");
        when(rateLimiter.reserve(A, UUID_1)).thenReturn(r);

        DmSendMessageRequest imgReq = new DmSendMessageRequest();
        imgReq.setPeerId("102");
        imgReq.setClientMsgId(UUID_1);
        imgReq.setType("IMAGE");
        imgReq.setMediaId("9001");

        // 他人媒体 -> 40401 并释放频控
        DmMedia other = new DmMedia();
        other.setUploaderId(C);
        other.setPeerId(B);
        when(mediaMapper.lockById(9001L)).thenReturn(other);
        assertThatThrownBy(() -> service.sendMessage(imgReq))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.NOT_FOUND);
        verify(rateLimiter).release(r);

        // 指定不同接收者 -> 40301
        DmMedia wrongPeer = new DmMedia();
        wrongPeer.setUploaderId(A);
        wrongPeer.setPeerId(C);
        when(mediaMapper.lockById(9001L)).thenReturn(wrongPeer);
        assertThatThrownBy(() -> service.sendMessage(imgReq))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.FORBIDDEN);

        // 已绑定 -> 40901
        DmMedia bound = new DmMedia();
        bound.setUploaderId(A);
        bound.setPeerId(B);
        bound.setStatus("BOUND");
        when(mediaMapper.lockById(9001L)).thenReturn(bound);
        assertThatThrownBy(() -> service.sendMessage(imgReq))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.CONFLICT);

        // 过期 TEMP -> 40901
        DmMedia temp = new DmMedia();
        temp.setUploaderId(A);
        temp.setPeerId(B);
        temp.setStatus("TEMP");
        when(mediaMapper.lockById(9001L)).thenReturn(temp);
        when(mediaMapper.bindIfTempAndUnexpired(9001L, A, B)).thenReturn(0);
        assertThatThrownBy(() -> service.sendMessage(imgReq))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.CONFLICT);
    }

    @Test
    void recallEnforcesOwnershipCleared120sAndIdempotency() {
        DmMessage msg = new DmMessage();
        msg.setId(3001L);
        msg.setConversationId(501L);
        msg.setSenderId(A);
        msg.setRecipientId(B);
        msg.setMsgType("TEXT");
        msg.setTextBody("secret");
        msg.setCreatedAt(LocalDateTime.of(2026, 12, 30, 13, 0, 0));

        DmMember mA = new DmMember();
        mA.setUserId(A);
        mA.setClearedUpToId(0L);
        when(messageMapper.selectById(3001L)).thenReturn(msg);
        when(memberMapper.lockByConversationAsc(501L)).thenReturn(List.of(mA));
        when(messageMapper.lockById(3001L)).thenReturn(msg);

        // 超时 -> 40901
        when(messageMapper.recallWithin120Seconds(3001L, A)).thenReturn(0);
        assertThatThrownBy(() -> service.recallMessage(3001L))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.CONFLICT);

        // 正常撤回 -> 脱敏 + 重算接收方未读 + 双方 outbox
        DmMessage recalled = new DmMessage();
        recalled.setId(3001L);
        recalled.setConversationId(501L);
        recalled.setSenderId(A);
        recalled.setRecipientId(B);
        recalled.setMsgType("TEXT");
        recalled.setTextBody("secret");
        recalled.setRecalledAt(LocalDateTime.of(2026, 12, 30, 13, 1, 0));
        when(messageMapper.recallWithin120Seconds(3001L, A)).thenReturn(1);
        when(messageMapper.lockById(3001L)).thenReturn(msg).thenReturn(recalled);

        DmMessageDTO dto = service.recallMessage(3001L);
        assertThat(dto.getText()).isNull();
        assertThat(dto.getRecalledAt()).isNotNull();
        verify(memberMapper).recountUnread(501L, B);
        verify(outboxService).append(DmOutboxService.MESSAGE_RECALLED, 501L, 3001L, A);
        verify(outboxService).append(DmOutboxService.MESSAGE_RECALLED, 501L, 3001L, B);
        verify(conversationMapper, never()).recordMessageSent(anyLong(), anyLong(), anyLong(), any(), anyBoolean());

        // 非发送者 -> 40301
        UserContext.set(new UserContext.UserPrincipal(B, "userB", "USER"));
        DmMember mB = new DmMember();
        mB.setUserId(B);
        mB.setClearedUpToId(0L);
        when(memberMapper.lockByConversationAsc(501L)).thenReturn(List.of(mB));
        when(messageMapper.lockById(3001L)).thenReturn(msg);
        assertThatThrownBy(() -> service.recallMessage(3001L))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.FORBIDDEN);

        // 非成员 -> 40401
        UserContext.set(new UserContext.UserPrincipal(C, "userC", "USER"));
        assertThatThrownBy(() -> service.recallMessage(3001L))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void clearConversationAndMarkReadAndSettingsAndUnreadWork() {
        // clear
        DmConversation c = conv(501L, LocalDateTime.now(), null, null);
        c.setLastMessageId(3005L);
        DmMember mA = new DmMember();
        mA.setUserId(A);
        mA.setClearedUpToId(0L);
        mA.setLastReadId(0L);
        when(conversationMapper.lockById(501L)).thenReturn(c);
        when(memberMapper.lockOneRow(501L, A)).thenReturn(mA);
        DmClearConversationResultDTO clr = service.clearConversation(501L);
        assertThat(clr.getClearedUpToId()).isEqualTo(3005L);
        assertThat(clr.isHidden()).isTrue();
        assertThat(clr.getUnreadCount()).isZero();
        verify(outboxService).append(DmOutboxService.CONVERSATION_CLEARED, 501L, 3005L, A);
        verify(outboxService, never()).append(DmOutboxService.CONVERSATION_CLEARED, 501L, 3005L, B);

        // markRead
        DmMessage cursorMsg = new DmMessage();
        cursorMsg.setId(3002L);
        cursorMsg.setConversationId(501L);
        when(messageMapper.selectById(3002L)).thenReturn(cursorMsg);
        DmMember after = new DmMember();
        after.setLastReadId(3002L);
        after.setUnreadCount(1L);
        when(memberMapper.selectOneRow(501L, A)).thenReturn(after);
        DmReadRequest rr = new DmReadRequest();
        rr.setLastReadId("3002");
        DmReadResultDTO readRes = service.markRead(501L, rr);
        assertThat(readRes.getLastReadId()).isEqualTo(3002L);
        assertThat(readRes.getUnreadCount()).isEqualTo(1L);
        verify(outboxService).append(DmOutboxService.READ_UPDATED, 501L, 3002L, A);

        // 非法 lastReadId 返回 40001
        DmReadRequest badRead = new DmReadRequest();
        badRead.setLastReadId("abc");
        assertThatThrownBy(() -> service.markRead(501L, badRead))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        DmReadRequest negRead = new DmReadRequest();
        negRead.setLastReadId("-1");
        assertThatThrownBy(() -> service.markRead(501L, negRead))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);

        // settings default ALL + invalid rejected
        when(settingMapper.selectById(A)).thenReturn(null);
        assertThat(service.getSettings().getReceivePolicy()).isEqualTo("ALL");
        DmSettingUpdateRequest bad = new DmSettingUpdateRequest();
        bad.setReceivePolicy("EVERYONE");
        assertThatThrownBy(() -> service.updateSettings(bad))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        DmSettingUpdateRequest good = new DmSettingUpdateRequest();
        good.setReceivePolicy("following_only");
        DmSettingDTO saved = service.updateSettings(good);
        assertThat(saved.getReceivePolicy()).isEqualTo("FOLLOWING_ONLY");
        verify(settingMapper).upsertPolicy(A, "FOLLOWING_ONLY");

        // stranger summary + unread count
        when(memberMapper.selectVisibleMemberViews(A)).thenReturn(List.of(
                Map.of("conversationId", 501L, "peerId", B, "unreadCount", 3,
                        "userLo", A, "userHi", B, "hiFirstSentAt", LocalDateTime.now())));
        when(userFollowMapper.selectList(any())).thenReturn(List.of());
        DmStrangerSummaryDTO ss = service.strangerSummary();
        assertThat(ss.getCount()).isEqualTo(1L);
        assertThat(ss.getUnreadCount()).isEqualTo(3L);
        assertThat(ss.getLatestSummary()).isEqualTo("收到一条陌生人消息");
        DmUnreadCountDTO uc = service.unreadCount();
        assertThat(uc.getCount()).isEqualTo(3L);
        assertThat(uc.getStrangerUnreadCount()).isEqualTo(3L);
        assertThat(uc.getPrimaryUnreadCount()).isZero();
    }

    @Test
    void listMessagesRejectsMutuallyExclusiveAndCrossConvCursorAndHiddenReturnsEmpty() {
        assertThatThrownBy(() -> service.listMessages(501L, 1L, 2L, 30))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> service.listMessages(501L, null, null, 0))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);

        DmMember m = new DmMember();
        m.setUserId(A);
        m.setIsHidden(0);
        when(memberMapper.selectOneRow(501L, A)).thenReturn(m);
        DmMessage otherConvMsg = new DmMessage();
        otherConvMsg.setId(99L);
        otherConvMsg.setConversationId(999L);
        when(messageMapper.selectById(99L)).thenReturn(otherConvMsg);
        assertThatThrownBy(() -> service.listMessages(501L, 99L, null, 30))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);

        m.setIsHidden(1);
        DmCursorPage<DmMessageDTO> hiddenPage = service.listMessages(501L, null, null, 30);
        assertThat(hiddenPage.getList()).isEmpty();
    }

    @Test
    void blockDeletesBothFollowsAndUnblockDoesNotRestore() {
        DmConversation c = conv(501L, LocalDateTime.now(), null, null);
        when(conversationMapper.lockByPair(A, B)).thenReturn(c);
        when(userFollowMapper.delete(any())).thenReturn(1).thenReturn(1);
        service.block(B);
        verify(blockMapper).insertIgnore(A, B);
        verify(eventPublisher, org.mockito.Mockito.times(2)).publish(any());
        verify(outboxService).append(DmOutboxService.PERMISSION_CHANGED, 501L, null, A);
        verify(outboxService).append(DmOutboxService.PERMISSION_CHANGED, 501L, null, B);

        when(blockMapper.delete(any())).thenReturn(1);
        service.unblock(B);
        verify(userFollowMapper, never()).insert(any(UserFollow.class));
    }

    @Test
    void uploadImageSkipsMediaOnPermissionDenyAndCompensatesOnDbFailure() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[]{1, 2, 3});
        // 等待态禁止上传图片
        DmConversation waitB = conv(501L, LocalDateTime.now(), null, null);
        when(conversationMapper.selectByPair(A, B)).thenReturn(waitB);
        when(blockMapper.countEitherDirection(A, B)).thenReturn(0L);
        when(settingMapper.selectById(B)).thenReturn(null);
        when(userFollowMapper.selectCount(any())).thenReturn(0L);

        assertThatThrownBy(() -> service.uploadImage(file, B))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.FORBIDDEN);
        verifyNoInteractions(mediaPrivateClient);

        // 允许后，落库失败触发补偿 delete
        DmConversation open = conv(501L, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now());
        when(conversationMapper.selectByPair(A, B)).thenReturn(open);
        when(mediaPrivateClient.upload(any(), eq("a.png"), eq("image/png")))
                .thenReturn(Result.ok(new DmPrivateObjectDTO("dm/2026/12/abc.png", "image/png", 3L)));
        when(mediaMapper.insert(any(DmMedia.class))).thenThrow(new RuntimeException("db down"));

        assertThatThrownBy(() -> service.uploadImage(file, B)).isInstanceOf(RuntimeException.class);
        verify(mediaPrivateClient).delete("dm/2026/12/abc.png");
    }

    @Test
    void readMessageImageReturnsExactHttpStatusesAndPayload() {
        // 未登录 -> 401
        UserContext.clear();
        assertThatThrownBy(() -> service.readMessageImage(3001L))
                .isInstanceOf(DmMessageImageException.class)
                .extracting("httpStatus").isEqualTo(HttpStatus.UNAUTHORIZED);

        // 封禁 -> 403
        UserContext.set(new UserContext.UserPrincipal(A, "userA", "USER"));
        when(userValidator.requireActive(eq(A), anyString())).thenThrow(BizException.forbidden("banned"));
        assertThatThrownBy(() -> service.readMessageImage(3001L))
                .isInstanceOf(DmMessageImageException.class)
                .extracting("httpStatus").isEqualTo(HttpStatus.FORBIDDEN);

        // 恢复正常，已撤回 -> 404
        lenient().doReturn(activeUser(A)).when(userValidator).requireActive(eq(A), anyString());
        DmMessage imgMsg = new DmMessage();
        imgMsg.setId(3001L);
        imgMsg.setConversationId(501L);
        imgMsg.setSenderId(A);
        imgMsg.setRecipientId(B);
        imgMsg.setMsgType("IMAGE");
        imgMsg.setMediaId(9001L);
        imgMsg.setRecalledAt(LocalDateTime.now());
        DmMember mA = new DmMember();
        mA.setIsHidden(0);
        mA.setClearedUpToId(0L);
        when(messageMapper.selectById(3001L)).thenReturn(imgMsg);
        when(memberMapper.selectOneRow(501L, A)).thenReturn(mA);
        assertThatThrownBy(() -> service.readMessageImage(3001L))
                .isInstanceOf(DmMessageImageException.class)
                .extracting("httpStatus").isEqualTo(HttpStatus.NOT_FOUND);

        // 正常读取
        imgMsg.setRecalledAt(null);
        DmMedia media = new DmMedia();
        media.setStatus("BOUND");
        media.setUploaderId(A);
        media.setPeerId(B);
        media.setContentType("image/png");
        media.setObjectKey("dm/2026/12/abc.png");
        when(mediaMapper.selectById(9001L)).thenReturn(media);
        when(mediaPrivateClient.download("dm/2026/12/abc.png"))
                .thenReturn(ResponseEntity.ok()
                        .contentType(MediaType.IMAGE_PNG)
                        .body(new byte[]{9, 8, 7}));
        DmService.ImagePayload payload = service.readMessageImage(3001L);
        assertThat(payload.contentType()).isEqualTo("image/png");
        assertThat(payload.bytes()).containsExactly(9, 8, 7);

        // R1-01：HTTP 200 JSON 伪装响应 -> 503，绝不当作 image/* 放行
        when(mediaPrivateClient.download("dm/2026/12/abc.png"))
                .thenReturn(ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":40401}".getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> service.readMessageImage(3001L))
                .isInstanceOf(DmMessageImageException.class)
                .extracting("httpStatus").isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        // R1-01：HTTP 200 image/svg+xml 非白名单 MIME -> 503
        when(mediaPrivateClient.download("dm/2026/12/abc.png"))
                .thenReturn(ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType("image/svg+xml"))
                        .body("<svg/>".getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> service.readMessageImage(3001L))
                .isInstanceOf(DmMessageImageException.class)
                .extracting("httpStatus").isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        // R1-01：HTTP 404 -> 404
        when(mediaPrivateClient.download("dm/2026/12/abc.png"))
                .thenReturn(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        assertThatThrownBy(() -> service.readMessageImage(3001L))
                .isInstanceOf(DmMessageImageException.class)
                .extracting("httpStatus").isEqualTo(HttpStatus.NOT_FOUND);

        // R1-01：HTTP 503 -> 503
        when(mediaPrivateClient.download("dm/2026/12/abc.png"))
                .thenReturn(ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build());
        assertThatThrownBy(() -> service.readMessageImage(3001L))
                .isInstanceOf(DmMessageImageException.class)
                .extracting("httpStatus").isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        // 存储故障 -> 503
        when(mediaPrivateClient.download("dm/2026/12/abc.png")).thenThrow(new RuntimeException("minio down"));
        assertThatThrownBy(() -> service.readMessageImage(3001L))
                .isInstanceOf(DmMessageImageException.class)
                .extracting("httpStatus").isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void uploadImageCompensationHandlesDeleteFailureResult() {
        MockMultipartFile file = new MockMultipartFile("file", "a.png", "image/png", new byte[]{1, 2, 3});
        DmConversation open = conv(501L, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now());
        when(conversationMapper.selectByPair(A, B)).thenReturn(open);
        when(blockMapper.countEitherDirection(A, B)).thenReturn(0L);
        when(settingMapper.selectById(B)).thenReturn(null);
        when(userFollowMapper.selectCount(any())).thenReturn(0L);
        when(mediaPrivateClient.upload(any(), eq("a.png"), eq("image/png")))
                .thenReturn(Result.ok(new DmPrivateObjectDTO("dm/2026/12/orphan.png", "image/png", 3L)));
        when(mediaMapper.insert(any(DmMedia.class))).thenThrow(new RuntimeException("db insert failed"));
        when(mediaPrivateClient.delete("dm/2026/12/orphan.png"))
                .thenReturn(Result.fail(ErrorCode.SERVER_ERROR, "delete failed"));

        assertThatThrownBy(() -> service.uploadImage(file, B))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("db insert failed");
        verify(mediaPrivateClient).delete("dm/2026/12/orphan.png");
    }

    @Test
    void uploadImagePropagatesFeignBadRequestAs40001WithParsedMessageAndFallback() {
        MockMultipartFile file = new MockMultipartFile("file", "bad.webp", "image/webp", new byte[]{1, 2, 3});
        DmConversation open = conv(501L, LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now());
        when(conversationMapper.selectByPair(A, B)).thenReturn(open);
        when(blockMapper.countEitherDirection(A, B)).thenReturn(0L);
        when(settingMapper.selectById(B)).thenReturn(null);
        when(userFollowMapper.selectCount(any())).thenReturn(0L);

        Request req = Request.create(Request.HttpMethod.POST, "/internal/media/private/objects",
                Map.of(), new byte[0], StandardCharsets.UTF_8, null);

        // 1) JSON 错误体：保留 message 并透传 40001
        byte[] jsonBody = "{\"code\":40001,\"message\":\"文件内容不是合法的 image/webp\"}".getBytes(StandardCharsets.UTF_8);
        FeignException.BadRequest jsonEx = new FeignException.BadRequest("Bad Request", req, jsonBody, Map.of());
        when(mediaPrivateClient.upload(any(), eq("bad.webp"), eq("image/webp"))).thenThrow(jsonEx);

        assertThatThrownBy(() -> service.uploadImage(file, B))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> {
                    BizException biz = (BizException) ex;
                    assertThat(biz.getCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                    assertThat(biz.getMessage()).isEqualTo("文件内容不是合法的 image/webp");
                });

        // 2) 非 JSON 错误体：兜底提示并仍透传 40001
        byte[] rawBody = "<html>bad request</html>".getBytes(StandardCharsets.UTF_8);
        FeignException.BadRequest rawEx = new FeignException.BadRequest("Bad Request", req, rawBody, Map.of());
        when(mediaPrivateClient.upload(any(), eq("bad.webp"), eq("image/webp"))).thenThrow(rawEx);

        assertThatThrownBy(() -> service.uploadImage(file, B))
                .isInstanceOf(BizException.class)
                .satisfies(ex -> {
                    BizException biz = (BizException) ex;
                    assertThat(biz.getCode()).isEqualTo(ErrorCode.BAD_REQUEST);
                    assertThat(biz.getMessage()).isEqualTo("图片内容不合法");
                });
    }

    // ---------- R1-03：死锁重试不提前释放频控 + 真实 TransactionSynchronization 回调 ----------

    @Test
    void sendMessageDeadlockRetrySuccessRetainsRateSlotAndFirstTimeCreatesConversation() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            DmConversation created = conv(502L, null, null, null);
            DmRateLimiter.Reservation res = new DmRateLimiter.Reservation("dm:rate:101", "slot-1");
            when(messageMapper.selectByClientMsgId(A, UUID_1)).thenReturn(null);
            when(rateLimiter.reserve(A, UUID_1)).thenReturn(res);
            // 第 1 次尝试锁会话抛出死锁，第 2 次尝试走 insertIgnore 建行后成功
            when(conversationMapper.lockByPair(A, B))
                    .thenThrow(new DeadlockLoserDataAccessException("deadlock", null))
                    .thenReturn(null)
                    .thenReturn(created);
            when(settingMapper.selectByUserIdForShare(B)).thenReturn(null);
            when(blockMapper.countEitherDirection(A, B)).thenReturn(0L);
            when(userFollowMapper.selectCount(any())).thenReturn(0L);
            when(messageMapper.insert(any(DmMessage.class))).thenAnswer(inv -> {
                DmMessage m = inv.getArgument(0);
                m.setId(3010L);
                return 1;
            });

            DmMessageDTO dto = service.sendMessage(textReq("102", UUID_1, "retry ok"));
            assertThat(dto.getId()).isEqualTo(3010L);
            verify(conversationMapper).insertIgnore(A, B);

            // 即便外部触发回滚/提交完成同步回调，也不应释放第 2 次已成功提交的频控槽位
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            verify(rateLimiter, never()).release(any());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void sendMessageReleasesRateSlotOnceOnAllDeadlocksDuplicateKeyAndInTxIdempotentHit() {
        // 1) 全部 3 次死锁失败 -> 准确释放 1 次
        DmRateLimiter.Reservation r1 = new DmRateLimiter.Reservation("dm:rate:101", "s1");
        when(messageMapper.selectByClientMsgId(A, UUID_1)).thenReturn(null);
        when(rateLimiter.reserve(A, UUID_1)).thenReturn(r1);
        when(conversationMapper.lockByPair(A, B))
                .thenThrow(new DeadlockLoserDataAccessException("dl1", null));
        assertThatThrownBy(() -> service.sendMessage(textReq("102", UUID_1, "fail")))
                .isInstanceOf(DeadlockLoserDataAccessException.class);
        verify(rateLimiter, times(1)).release(r1);

        // 2) DuplicateKeyException 兜底命中已提交并发消息 -> 释放 1 次并幂等返回
        String uuid2 = "11111111-2222-3333-4444-555555555555";
        DmRateLimiter.Reservation r2 = new DmRateLimiter.Reservation("dm:rate:101", "s2");
        byte[] digest2 = DmServiceImpl.computeRequestDigest(B, "TEXT", "dup", null);
        DmMessage winner = new DmMessage();
        winner.setId(3020L);
        winner.setConversationId(501L);
        winner.setSenderId(A);
        winner.setRecipientId(B);
        winner.setClientMsgId(uuid2);
        winner.setRequestDigest(digest2);
        winner.setMsgType("TEXT");
        winner.setTextBody("dup");
        winner.setCreatedAt(LocalDateTime.of(2026, 12, 30, 13, 0, 0));

        DmMember mA = new DmMember();
        mA.setClearedUpToId(0L);
        when(memberMapper.selectOneRow(501L, A)).thenReturn(mA);
        when(rateLimiter.reserve(A, uuid2)).thenReturn(r2);
        when(messageMapper.selectByClientMsgId(A, uuid2)).thenReturn(null).thenReturn(null).thenReturn(winner);
        DmConversation c = conv(501L, null, null, null);
        org.mockito.Mockito.doReturn(c).when(conversationMapper).lockByPair(A, B);
        when(settingMapper.selectByUserIdForShare(B)).thenReturn(null);
        when(blockMapper.countEitherDirection(A, B)).thenReturn(0L);
        when(userFollowMapper.selectCount(any())).thenReturn(0L);
        when(messageMapper.insert(any(DmMessage.class))).thenThrow(new DuplicateKeyException("uk_dm_msg_client"));

        DmMessageDTO dupRes = service.sendMessage(textReq("102", uuid2, "dup"));
        assertThat(dupRes.getId()).isEqualTo(3020L);
        verify(rateLimiter, times(1)).release(r2);

        // 3) 持锁后事务内幂等命中 -> 释放 1 次并返回已有消息
        String uuid3 = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        DmRateLimiter.Reservation r3 = new DmRateLimiter.Reservation("dm:rate:101", "s3");
        byte[] digest3 = DmServiceImpl.computeRequestDigest(B, "TEXT", "in-tx", null);
        DmMessage inTxExisting = new DmMessage();
        inTxExisting.setId(3030L);
        inTxExisting.setConversationId(501L);
        inTxExisting.setSenderId(A);
        inTxExisting.setRecipientId(B);
        inTxExisting.setClientMsgId(uuid3);
        inTxExisting.setRequestDigest(digest3);
        inTxExisting.setMsgType("TEXT");
        inTxExisting.setTextBody("in-tx");
        when(rateLimiter.reserve(A, uuid3)).thenReturn(r3);
        when(messageMapper.selectByClientMsgId(A, uuid3)).thenReturn(null).thenReturn(inTxExisting);

        DmMessageDTO inTxRes = service.sendMessage(textReq("102", uuid3, "in-tx"));
        assertThat(inTxRes.getId()).isEqualTo(3030L);
        verify(rateLimiter, times(1)).release(r3);
    }

    @Test
    void blockRegistersAfterCommitSynchronizationAndPublishesOnlyOnCommit() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            DmConversation c = conv(501L, LocalDateTime.now(), null, null);
            when(conversationMapper.lockByPair(A, B)).thenReturn(c);
            when(userFollowMapper.delete(any())).thenReturn(1).thenReturn(1);

            service.block(B);
            // 提交前不得发布 MQ
            verifyNoInteractions(eventPublisher);
            List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
            assertThat(syncs).hasSize(1);
            syncs.forEach(TransactionSynchronization::afterCommit);
            verify(eventPublisher, times(2)).publish(any());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    // ---------- R1-09：listConversations / listBlocks / listMessages 完整分页与游标校验 ----------

    @Test
    void listConversationsHandlesPrimaryStrangerCursorEncodingCrossUserCrossBoxAndLenientPeers() {
        LocalDateTime t1 = LocalDateTime.of(2026, 12, 30, 13, 0, 0, 0);
        LocalDateTime t2 = LocalDateTime.of(2026, 12, 30, 12, 59, 0, 123_000_000);
        Map<String, Object> row1 = new HashMap<>();
        row1.put("conversationId", 501L);
        row1.put("peerId", B);
        row1.put("userLo", A);
        row1.put("loFirstSentAt", t1);
        row1.put("hiFirstSentAt", null);
        row1.put("convUnlockedAt", null);
        row1.put("clearedUpToId", 0L);
        row1.put("convLastMessageId", 3002L);
        row1.put("lastMessageAt", t1);
        row1.put("unreadCount", 2L);
        row1.put("lastReadId", 3000L);

        Map<String, Object> row2 = new HashMap<>(row1);
        row2.put("conversationId", 502L);
        row2.put("peerId", C);
        row2.put("lastMessageAt", t2);

        when(memberMapper.selectInboxPage(eq(A), eq(false), any(), any(), eq(2)))
                .thenReturn(List.of(row1, row2));
        DmMessage lastMsg = new DmMessage();
        lastMsg.setId(3002L);
        lastMsg.setSenderId(A);
        lastMsg.setMsgType("TEXT");
        lastMsg.setTextBody("hello preview");
        when(messageMapper.selectLastVisible(501L, 0L)).thenReturn(lastMsg);
        when(blockMapper.countEitherDirection(A, B)).thenReturn(0L);
        UserInfoDTO peerB = activeUser(B);
        peerB.setNickname("林远");
        peerB.setAvatarUrl("/avatar/b.png");
        when(userClient.batchGetByIds(anyList())).thenReturn(Result.ok(Map.of(B, peerB)));

        DmCursorPage<DmConversationItemDTO> page = service.listConversations("primary", null, 1);
        assertThat(page.isHasMore()).isTrue();
        assertThat(page.getNextCursor()).isNotBlank();
        assertThat(page.getList()).hasSize(1);
        DmConversationItemDTO item = page.getList().get(0);
        assertThat(item.getPeerName()).isEqualTo("林远");
        assertThat(item.getPeerAvatar()).isEqualTo("/avatar/b.png");
        assertThat(item.getBox()).isEqualTo("PRIMARY");
        assertThat(item.getLatestSummary()).isEqualTo("hello preview");
        assertThat(item.isWaitingForReply()).isTrue();
        assertThat(item.isUnlocked()).isFalse();
        assertThat(item.getUnreadCount()).isEqualTo(2L);

        // 游标时间必须包含毫秒（yyyy-MM-dd HH:mm:ss.SSS）
        String decoded = new String(Base64.getUrlDecoder().decode(page.getNextCursor()), StandardCharsets.UTF_8);
        assertThat(decoded).isEqualTo(A + "|PRIMARY|2026-12-30 13:00:00.000|501");

        // 合法游标翻页（且用户批量查询失败时宽容降级）
        when(memberMapper.selectInboxPage(eq(A), eq(false), eq("2026-12-30 13:00:00.000"), eq(501L), eq(2)))
                .thenReturn(List.of());
        DmCursorPage<DmConversationItemDTO> empty = service.listConversations("PRIMARY", page.getNextCursor(), 1);
        assertThat(empty.getList()).isEmpty();
        assertThat(empty.isHasMore()).isFalse();

        // STRANGER 列表 + batchUsersLenient 抛异常降级
        when(memberMapper.selectInboxPage(eq(A), eq(true), eq(null), eq(null), eq(21)))
                .thenReturn(List.of(row1));
        when(userClient.batchGetByIds(anyList())).thenThrow(new RuntimeException("user-service down"));
        DmCursorPage<DmConversationItemDTO> strangerPage = service.listConversations("STRANGER", null, 20);
        assertThat(strangerPage.getList()).hasSize(1);
        assertThat(strangerPage.getList().get(0).getPeerName()).isNull();

        // 跨分组游标拒绝 -> 40001
        assertThatThrownBy(() -> service.listConversations("STRANGER", page.getNextCursor(), 20))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        // 跨用户游标拒绝 -> 40001
        String otherUserCursor = Base64.getUrlEncoder().withoutPadding()
                .encodeToString((C + "|PRIMARY|2026-12-30 13:00:00.000|501").getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.listConversations("PRIMARY", otherUserCursor, 20))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        // 畸形时间游标拒绝 -> 40001
        String badTimeCursor = Base64.getUrlEncoder().withoutPadding()
                .encodeToString((A + "|PRIMARY|not-a-date|501").getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.listConversations("PRIMARY", badTimeCursor, 20))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        // 非法 box -> 40001
        assertThatThrownBy(() -> service.listConversations("UNKNOWN", null, 20))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void listBlocksHandlesPaginationCursorAndRejectsInvalidOrCrossUserCursor() {
        LocalDateTime t = LocalDateTime.of(2026, 12, 29, 18, 20, 0, 0);
        Map<String, Object> r1 = Map.of("blockedId", B, "createdAt", t);
        Map<String, Object> r2 = Map.of("blockedId", C, "createdAt", t.minusMinutes(1));
        when(blockMapper.selectBlockedPage(eq(A), any(), any(), eq(2))).thenReturn(List.of(r1, r2));
        UserInfoDTO uB = activeUser(B);
        uB.setNickname("小张");
        when(userClient.batchGetByIds(anyList())).thenReturn(Result.ok(Map.of(B, uB)));

        DmCursorPage<DmBlockItemDTO> page = service.listBlocks(null, 1);
        assertThat(page.isHasMore()).isTrue();
        assertThat(page.getList()).hasSize(1);
        assertThat(page.getList().get(0).getBlockedName()).isEqualTo("小张");
        String decoded = new String(Base64.getUrlDecoder().decode(page.getNextCursor()), StandardCharsets.UTF_8);
        assertThat(decoded).isEqualTo(A + "|2026-12-29 18:20:00.000|" + B);

        // 合法游标翻页空页
        when(blockMapper.selectBlockedPage(eq(A), eq("2026-12-29 18:20:00.000"), eq(B), eq(2)))
                .thenReturn(List.of());
        assertThat(service.listBlocks(page.getNextCursor(), 1).getList()).isEmpty();

        // 跨用户与畸形游标 -> 40001
        String crossCursor = Base64.getUrlEncoder().withoutPadding()
                .encodeToString((C + "|2026-12-29 18:20:00.000|" + B).getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> service.listBlocks(crossCursor, 10))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        assertThatThrownBy(() -> service.listBlocks("!!!bad!!!", 10))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
    }

    @Test
    void listMessagesCoversHistoryCompensationHasMoreAndRecalledMasking() {
        DmMember m = new DmMember();
        m.setUserId(A);
        m.setIsHidden(0);
        when(memberMapper.selectOneRow(501L, A)).thenReturn(m);

        DmMessage normal = new DmMessage();
        normal.setId(3001L);
        normal.setConversationId(501L);
        normal.setSenderId(A);
        normal.setRecipientId(B);
        normal.setMsgType("TEXT");
        normal.setTextBody("normal body");
        normal.setCreatedAt(LocalDateTime.of(2026, 12, 30, 13, 0, 0));

        DmMessage recalled = new DmMessage();
        recalled.setId(3002L);
        recalled.setConversationId(501L);
        recalled.setSenderId(B);
        recalled.setRecipientId(A);
        recalled.setMsgType("IMAGE");
        recalled.setMediaId(9001L);
        recalled.setTextBody("should-not-leak");
        recalled.setCreatedAt(LocalDateTime.of(2026, 12, 30, 13, 0, 10));
        recalled.setRecalledAt(LocalDateTime.of(2026, 12, 30, 13, 0, 20));

        DmMessage extra = new DmMessage();
        extra.setId(3003L);
        extra.setConversationId(501L);

        // 首次历史页 + hasMore + 列表内撤回脱敏
        when(messageMapper.selectHistoryPage(501L, A, null, 3))
                .thenReturn(List.of(normal, recalled, extra));
        DmCursorPage<DmMessageDTO> hist = service.listMessages(501L, null, null, 2);
        assertThat(hist.isHasMore()).isTrue();
        assertThat(hist.getNextCursor()).isEqualTo("3002");
        assertThat(hist.getList().get(0).getText()).isEqualTo("normal body");
        assertThat(hist.getList().get(1).getText()).isNull();
        assertThat(hist.getList().get(1).getMediaId()).isNull();
        assertThat(hist.getList().get(1).getImageUrl()).isNull();
        assertThat(hist.getList().get(1).getRecalledAt()).isNotNull();

        // beforeId 历史页
        when(messageMapper.selectById(3003L)).thenReturn(extra);
        when(messageMapper.selectHistoryPage(501L, A, 3003L, 3)).thenReturn(List.of(normal));
        DmCursorPage<DmMessageDTO> beforePage = service.listMessages(501L, 3003L, null, 2);
        assertThat(beforePage.isHasMore()).isFalse();
        assertThat(beforePage.getList()).hasSize(1);

        // afterId 补偿页
        when(messageMapper.selectById(3001L)).thenReturn(normal);
        when(messageMapper.selectCompensationPage(501L, A, 3001L, 3)).thenReturn(List.of(recalled));
        DmCursorPage<DmMessageDTO> afterPage = service.listMessages(501L, null, 3001L, 2);
        assertThat(afterPage.isHasMore()).isFalse();
        assertThat(afterPage.getList()).hasSize(1);
        assertThat(afterPage.getList().get(0).getMediaId()).isNull();
    }
}
