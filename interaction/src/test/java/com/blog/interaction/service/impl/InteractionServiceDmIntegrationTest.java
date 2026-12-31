package com.blog.interaction.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ReportDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.CommentInternalClient;
import com.blog.contract.feign.UserClient;
import com.blog.interaction.dm.entity.DmConversation;
import com.blog.interaction.dm.entity.DmMember;
import com.blog.interaction.dm.entity.DmMessage;
import com.blog.interaction.dm.mapper.DmBlockMapper;
import com.blog.interaction.dm.mapper.DmConversationMapper;
import com.blog.interaction.dm.mapper.DmMemberMapper;
import com.blog.interaction.dm.mapper.DmMessageMapper;
import com.blog.interaction.dm.service.DmOutboxService;
import com.blog.interaction.dto.ReportCreateRequest;
import com.blog.interaction.dto.ReportHandleRequest;
import com.blog.interaction.entity.ContentReport;
import com.blog.interaction.entity.UserFollow;
import com.blog.interaction.mapper.ArticleFavoriteMapper;
import com.blog.interaction.mapper.ArticleLikeMapper;
import com.blog.interaction.mapper.ContentReportMapper;
import com.blog.interaction.mapper.UserFollowMapper;
import com.blog.interaction.mq.InteractionEventPublisher;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** InteractionServiceImpl 私信联动（follow 拉黑/精确解锁 + MESSAGE 举报/脱敏/处置白名单）单测。 */
@ExtendWith(MockitoExtension.class)
class InteractionServiceDmIntegrationTest {

    private static final long A = 101L;
    private static final long B = 102L;
    private static final long C = 103L;
    private static final long ADMIN = 1L;

    @Mock private ArticleLikeMapper likeMapper;
    @Mock private ArticleFavoriteMapper favMapper;
    @Mock private UserFollowMapper followMapper;
    @Mock private ContentReportMapper reportMapper;
    @Mock private ArticleInternalClient articleClient;
    @Mock private CommentInternalClient commentClient;
    @Mock private UserClient userClient;
    @Mock private InteractionEventPublisher publisher;
    @Mock private DmConversationMapper convMapper;
    @Mock private DmBlockMapper blockMapper;
    @Mock private DmMemberMapper memberMapper;
    @Mock private DmMessageMapper msgMapper;
    @Mock private DmOutboxService outboxService;
    @Mock private PlatformTransactionManager txManager;

    private InteractionServiceImpl service;

    @BeforeAll
    static void initMeta() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, UserFollow.class);
        TableInfoHelper.initTableInfo(assistant, ContentReport.class);
    }

    @BeforeEach
    void setUp() {
        service = new InteractionServiceImpl(likeMapper, favMapper, followMapper, reportMapper,
                articleClient, commentClient, userClient, publisher,
                convMapper, blockMapper, memberMapper, msgMapper, outboxService, txManager);
        lenient().when(txManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        lenient().when(userClient.batchGetByIds(anyList())).thenReturn(Result.ok(Map.of()));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void followBlockedIsDeniedAndWaitBUnlocksWhileNoMessageDoesNotUnlock() {
        UserContext.set(new UserContext.UserPrincipal(B, "userB", "USER"));
        UserInfoDTO target = new UserInfoDTO();
        target.setId(A);
        target.setStatus("ACTIVE");
        when(userClient.getById(A)).thenReturn(Result.ok(target));

        DmConversation conv = new DmConversation();
        conv.setId(501L);
        conv.setUserLo(A);
        conv.setUserHi(B);
        when(convMapper.lockByPair(A, B)).thenReturn(conv);

        // 双向拉黑 -> 40301
        when(blockMapper.countEitherDirection(B, A)).thenReturn(1L);
        assertThatThrownBy(() -> service.follow(A))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.FORBIDDEN);

        // 无消息往来 -> 不解锁
        when(blockMapper.countEitherDirection(B, A)).thenReturn(0L);
        when(followMapper.insert(any(UserFollow.class))).thenReturn(1);
        service.follow(A);
        verify(convMapper, never()).unlockIfLocked(501L);

        // 精确 WAIT_B（A 已首发，B 未发）-> 回关持久化永久解锁并写 outbox
        conv.setLoFirstSentAt(LocalDateTime.now());
        when(convMapper.unlockIfLocked(501L)).thenReturn(1);
        service.follow(A);
        verify(convMapper).unlockIfLocked(501L);
        verify(outboxService).append(DmOutboxService.PERMISSION_CHANGED, 501L, null, B);
        verify(outboxService).append(DmOutboxService.PERMISSION_CHANGED, 501L, null, A);
    }

    @Test
    void messageReportCoversRecipientMaskingSelfNonMemberClearedAndInFlightDup() {
        DmMessage msg = new DmMessage();
        msg.setId(3001L);
        msg.setConversationId(501L);
        msg.setSenderId(A);
        msg.setRecipientId(B);
        msg.setMsgType("TEXT");
        msg.setTextBody("abusive message");
        msg.setRecalledAt(LocalDateTime.now()); // 撤回后仍可举报

        DmMember mB = new DmMember();
        mB.setClearedUpToId(0L);
        when(msgMapper.selectById(3001L)).thenReturn(msg);
        when(msgMapper.lockById(3001L)).thenReturn(msg);
        when(memberMapper.lockOneRow(501L, B)).thenReturn(mB);

        ReportCreateRequest req = new ReportCreateRequest();
        req.setTargetType("MESSAGE");
        req.setTargetId(3001L);
        req.setReasonType("ABUSE");
        req.setReasonDetail("😀".repeat(600));

        // B 举报成功 -> 普通端响应 targetSnippet 为 null，落库保留快照且按 code point 截断 <= 500
        UserContext.set(new UserContext.UserPrincipal(B, "userB", "USER"));
        when(reportMapper.lockInFlightReportIds(B, "MESSAGE", 3001L)).thenReturn(List.of());
        ReportDTO userResp = service.createReport(req);
        assertThat(userResp.getTargetSnippet()).isNull();
        ArgumentCaptor<ContentReport> cap = ArgumentCaptor.forClass(ContentReport.class);
        verify(reportMapper).insert(cap.capture());
        assertThat(cap.getValue().getTargetAuthorId()).isEqualTo(A);
        assertThat(cap.getValue().getTargetSnippet()).isEqualTo("abusive message");
        assertThat(cap.getValue().getReasonDetail().codePointCount(0, cap.getValue().getReasonDetail().length())).isEqualTo(500);

        // 并发在途重复 -> 40901
        when(reportMapper.lockInFlightReportIds(B, "MESSAGE", 3001L)).thenReturn(List.of(88L));
        assertThatThrownBy(() -> service.createReport(req))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.CONFLICT);

        // B 已清除 -> 40401
        mB.setClearedUpToId(3001L);
        assertThatThrownBy(() -> service.createReport(req))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.NOT_FOUND);

        // A 自举报 -> 40301
        UserContext.set(new UserContext.UserPrincipal(A, "userA", "USER"));
        DmMember mA = new DmMember();
        mA.setClearedUpToId(0L);
        when(memberMapper.lockOneRow(501L, A)).thenReturn(mA);
        assertThatThrownBy(() -> service.createReport(req))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.FORBIDDEN);

        // C 非成员 -> 40401
        UserContext.set(new UserContext.UserPrincipal(C, "userC", "USER"));
        when(memberMapper.lockOneRow(501L, C)).thenReturn(null);
        assertThatThrownBy(() -> service.createReport(req))
                .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void adminReportRetainsSnippetAndRejectsDisallowedMessageActions() {
        UserContext.set(new UserContext.UserPrincipal(ADMIN, "admin", "ADMIN"));
        ContentReport report = new ContentReport();
        report.setId(55L);
        report.setReporterId(B);
        report.setTargetType("MESSAGE");
        report.setTargetId(3001L);
        report.setTargetAuthorId(A);
        report.setTargetSnippet("[图片消息]");
        report.setStatus("PENDING");
        when(reportMapper.selectById(55L)).thenReturn(report);

        assertThat(service.adminReport(55L).getTargetSnippet()).isEqualTo("[图片消息]");

        // 非法动作 -> 40001 且无 DB 更新或事件
        for (String badAction : List.of("TAKEDOWN_ARTICLE", "HIDE_COMMENT", "TAKEDOWN_AND_BAN", "HIDE_AND_BAN")) {
            ReportHandleRequest bad = new ReportHandleRequest();
            bad.setStatus("RESOLVED");
            bad.setHandleAction(badAction);
            assertThatThrownBy(() -> service.handleReport(55L, bad))
                    .isInstanceOf(BizException.class).extracting("code").isEqualTo(ErrorCode.BAD_REQUEST);
        }
        verify(reportMapper, never()).update(any(), any());
        verify(publisher, never()).publishHandled(any());

        // 合法动作 DISMISS / BAN_USER / NONE
        when(reportMapper.update(any(), any())).thenReturn(1);
        ReportHandleRequest ok = new ReportHandleRequest();
        ok.setStatus("RESOLVED");
        ok.setHandleAction("BAN_USER");
        ReportDTO handled = service.handleReport(55L, ok);
        assertThat(handled.getStatus()).isEqualTo("RESOLVED");
        verify(publisher).publishHandled(any());
    }

    @Test
    void unfollowLocksConversationAndAppendsPermissionChangedAndFollowRetriesDeadlock() {
        UserContext.set(new UserContext.UserPrincipal(B, "userB", "USER"));
        DmConversation conv = new DmConversation();
        conv.setId(501L);
        conv.setUserLo(A);
        conv.setUserHi(B);
        when(convMapper.lockByPair(A, B)).thenReturn(conv);
        when(followMapper.delete(any())).thenReturn(1);

        service.unfollow(A);
        verify(convMapper).lockByPair(A, B);
        verify(outboxService).append(DmOutboxService.PERMISSION_CHANGED, 501L, null, B);
        verify(outboxService).append(DmOutboxService.PERMISSION_CHANGED, 501L, null, A);

        // follow 遇死锁重试成功
        UserInfoDTO target = new UserInfoDTO();
        target.setId(A);
        target.setStatus("ACTIVE");
        when(userClient.getById(A)).thenReturn(Result.ok(target));
        when(blockMapper.countEitherDirection(B, A)).thenReturn(0L);
        when(followMapper.insert(any(UserFollow.class)))
                .thenThrow(new org.springframework.dao.DeadlockLoserDataAccessException("deadlock", null))
                .thenReturn(1);
        service.follow(A);
        verify(followMapper, org.mockito.Mockito.times(2)).insert(any(UserFollow.class));
    }
}
