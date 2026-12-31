package com.blog.interaction.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.common.core.BizException;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.dto.CommentMetaDTO;
import com.blog.contract.dto.ReportDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.event.ReportEvent;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.CommentInternalClient;
import com.blog.contract.feign.UserClient;
import com.blog.interaction.dto.ReportCreateRequest;
import com.blog.interaction.dto.ReportHandleRequest;
import com.blog.interaction.entity.ArticleFavorite;
import com.blog.interaction.entity.ArticleLike;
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
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 举报提交与管理端处置的纯 Mockito 单测（不连 MySQL/MQ/Feign）。 */
@ExtendWith(MockitoExtension.class)
class InteractionServiceImplReportTest {

    private static final long USER_ID = 7L;
    private static final long ADMIN_ID = 1L;
    private static final long TARGET_ID = 100L;
    private static final long TARGET_AUTHOR_ID = 5L;

    @Mock
    private ArticleLikeMapper articleLikeMapper;
    @Mock
    private ArticleFavoriteMapper articleFavoriteMapper;
    @Mock
    private UserFollowMapper userFollowMapper;
    @Mock
    private ContentReportMapper contentReportMapper;
    @Mock
    private ArticleInternalClient articleInternalClient;
    @Mock
    private CommentInternalClient commentInternalClient;
    @Mock
    private UserClient userClient;
    @Mock
    private InteractionEventPublisher eventPublisher;

    @Captor
    private ArgumentCaptor<ContentReport> reportCaptor;
    @Captor
    private ArgumentCaptor<ReportEvent> reportEventCaptor;

    private InteractionServiceImpl interactionService;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        assistant.setCurrentNamespace("com.blog.interaction.mapper.ContentReportMapper");
        TableInfoHelper.initTableInfo(assistant, ArticleLike.class);
        TableInfoHelper.initTableInfo(assistant, ArticleFavorite.class);
        TableInfoHelper.initTableInfo(assistant, UserFollow.class);
        TableInfoHelper.initTableInfo(assistant, ContentReport.class);
    }

    @BeforeEach
    void setUp() {
        interactionService = new InteractionServiceImpl(articleLikeMapper, articleFavoriteMapper,
                userFollowMapper, contentReportMapper, articleInternalClient, commentInternalClient,
                userClient, eventPublisher);
    }

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    private void loginAsUser() {
        UserContext.set(new UserContext.UserPrincipal(USER_ID, "bob", "USER"));
    }

    private void loginAsAdmin() {
        UserContext.set(new UserContext.UserPrincipal(ADMIN_ID, "admin", "ADMIN"));
    }

    private static ReportCreateRequest reportRequest(String targetType, Long targetId, String reasonType) {
        ReportCreateRequest request = new ReportCreateRequest();
        request.setTargetType(targetType);
        request.setTargetId(targetId);
        request.setReasonType(reasonType);
        return request;
    }

    private static ArticleIndexDTO article(long id, long authorId, String title) {
        ArticleIndexDTO dto = new ArticleIndexDTO();
        dto.setId(id);
        dto.setAuthorId(authorId);
        dto.setTitle(title);
        dto.setStatus("PUBLISHED");
        return dto;
    }

    private static ArticleIndexDTO article(long id, long authorId, String title, String status) {
        ArticleIndexDTO dto = article(id, authorId, title);
        dto.setStatus(status);
        return dto;
    }

    private static ContentReport savedReport(long id, long reporterId, String targetType, Long targetAuthorId) {
        ContentReport report = new ContentReport();
        report.setId(id);
        report.setReporterId(reporterId);
        report.setTargetType(targetType);
        report.setTargetId(TARGET_ID);
        report.setTargetAuthorId(targetAuthorId);
        report.setTargetSnippet("snippet");
        report.setReasonType("SPAM");
        report.setStatus("PENDING");
        report.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        return report;
    }

    private void stubUsersFound() {
        when(userClient.batchGetByIds(anyList())).thenAnswer(inv ->
                Result.ok(Map.of(USER_ID, user(USER_ID, "bob", "Bob"),
                        TARGET_AUTHOR_ID, user(TARGET_AUTHOR_ID, "alice", "Alice"))));
    }

    private static UserInfoDTO user(long id, String username, String nickname) {
        UserInfoDTO dto = new UserInfoDTO();
        dto.setId(id);
        dto.setUsername(username);
        dto.setNickname(nickname);
        return dto;
    }

    // ------------------------------------------------------------ 提交举报

    @Test
    void createReport_articleSnapshotsAuthorAndTitle() {
        loginAsUser();
        when(articleInternalClient.getById(TARGET_ID))
                .thenReturn(Result.ok(article(TARGET_ID, TARGET_AUTHOR_ID, "Bad Post")));
        when(contentReportMapper.lockInFlightReportIds(USER_ID, "ARTICLE", TARGET_ID)).thenReturn(List.of());
        when(contentReportMapper.insert(any(ContentReport.class))).thenReturn(1);
        stubUsersFound();

        ReportDTO dto = interactionService.createReport(reportRequest("article", TARGET_ID, "SPAM"));

        verify(contentReportMapper).insert(reportCaptor.capture());
        ContentReport saved = reportCaptor.getValue();
        assertThat(saved.getReporterId()).isEqualTo(USER_ID);
        assertThat(saved.getTargetType()).isEqualTo("ARTICLE");
        assertThat(saved.getTargetId()).isEqualTo(TARGET_ID);
        assertThat(saved.getTargetAuthorId()).isEqualTo(TARGET_AUTHOR_ID);
        assertThat(saved.getTargetSnippet()).isEqualTo("Bad Post");
        assertThat(saved.getReasonType()).isEqualTo("SPAM");
        assertThat(saved.getStatus()).isEqualTo("PENDING");
        assertThat(saved.getCreatedAt()).isNotNull();

        assertThat(dto.getReporterId()).isEqualTo(USER_ID);
        assertThat(dto.getReporterName()).isEqualTo("Bob");
        assertThat(dto.getTargetAuthorName()).isEqualTo("Alice");
    }

    @Test
    void createReport_commentSnapshotsAuthorAndSnippet() {
        loginAsUser();
        when(commentInternalClient.getById(9L))
                .thenReturn(Result.ok(new CommentMetaDTO(9L, TARGET_ID, TARGET_AUTHOR_ID, "spammy words", "APPROVED")));
        when(contentReportMapper.lockInFlightReportIds(USER_ID, "COMMENT", 9L)).thenReturn(List.of());
        when(contentReportMapper.insert(any(ContentReport.class))).thenReturn(1);
        stubUsersFound();

        interactionService.createReport(reportRequest("COMMENT", 9L, "ABUSE"));

        verify(contentReportMapper).insert(reportCaptor.capture());
        assertThat(reportCaptor.getValue().getTargetType()).isEqualTo("COMMENT");
        assertThat(reportCaptor.getValue().getTargetAuthorId()).isEqualTo(TARGET_AUTHOR_ID);
        assertThat(reportCaptor.getValue().getTargetSnippet()).isEqualTo("spammy words");
        verifyNoInteractions(articleInternalClient);
    }

    @Test
    void createReport_reasonTypeCaseInsensitive() {
        loginAsUser();
        when(articleInternalClient.getById(TARGET_ID))
                .thenReturn(Result.ok(article(TARGET_ID, TARGET_AUTHOR_ID, "Bad Post")));
        when(contentReportMapper.lockInFlightReportIds(USER_ID, "ARTICLE", TARGET_ID)).thenReturn(List.of());
        when(contentReportMapper.insert(any(ContentReport.class))).thenReturn(1);
        stubUsersFound();

        interactionService.createReport(reportRequest("Article", TARGET_ID, "spam"));

        verify(contentReportMapper).insert(reportCaptor.capture());
        assertThat(reportCaptor.getValue().getTargetType()).isEqualTo("ARTICLE");
        assertThat(reportCaptor.getValue().getReasonType()).isEqualTo("SPAM");
    }

    @Test
    void createReport_requiresLogin40101() {
        assertThatThrownBy(() -> interactionService.createReport(reportRequest("ARTICLE", TARGET_ID, "SPAM")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40101);
        verifyNoInteractions(contentReportMapper, articleInternalClient, commentInternalClient);
    }

    @Test
    void createReport_missingTargetId40001() {
        loginAsUser();

        assertThatThrownBy(() -> interactionService.createReport(reportRequest("ARTICLE", null, "SPAM")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
    }

    @Test
    void createReport_invalidTargetType40001() {
        loginAsUser();

        assertThatThrownBy(() -> interactionService.createReport(reportRequest("USER", TARGET_ID, "SPAM")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
        assertThatThrownBy(() -> interactionService.createReport(reportRequest(null, TARGET_ID, "SPAM")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
    }

    @Test
    void createReport_invalidReasonType40001() {
        loginAsUser();

        assertThatThrownBy(() -> interactionService.createReport(reportRequest("ARTICLE", TARGET_ID, "RUDE")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
        assertThatThrownBy(() -> interactionService.createReport(reportRequest("ARTICLE", TARGET_ID, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
    }

    @Test
    void createReport_missingArticle40401() {
        loginAsUser();
        when(articleInternalClient.getById(TARGET_ID)).thenReturn(Result.fail(40401, "文章不存在"));

        assertThatThrownBy(() -> interactionService.createReport(reportRequest("ARTICLE", TARGET_ID, "SPAM")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(contentReportMapper, never()).insert(any(ContentReport.class));
    }

    @Test
    void createReport_missingComment40401() {
        loginAsUser();
        when(commentInternalClient.getById(9L)).thenReturn(Result.fail(40401, "评论不存在"));

        assertThatThrownBy(() -> interactionService.createReport(reportRequest("COMMENT", 9L, "SPAM")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(contentReportMapper, never()).insert(any(ContentReport.class));
    }

    // ------------------------------------------------ P1-5：目标状态门禁

    @Test
    void createReport_nonPublishedArticleBlocked_with40401() {
        loginAsUser();
        for (String hidden : List.of("DRAFT", "OFFLINE", "TAKEDOWN", "PENDING_REVIEW")) {
            when(articleInternalClient.getById(TARGET_ID))
                    .thenReturn(Result.ok(article(TARGET_ID, TARGET_AUTHOR_ID, "Bad Post", hidden)));

            assertThatThrownBy(() -> interactionService.createReport(reportRequest("ARTICLE", TARGET_ID, "SPAM")))
                    .as("文章状态 %s 必须禁止举报", hidden)
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(40401);
        }
        verify(contentReportMapper, never()).insert(any(ContentReport.class));
    }

    @Test
    void createReport_nonApprovedCommentBlocked_with40401() {
        loginAsUser();
        for (String hidden : List.of("PENDING", "REJECTED")) {
            when(commentInternalClient.getById(9L))
                    .thenReturn(Result.ok(new CommentMetaDTO(9L, TARGET_ID, TARGET_AUTHOR_ID, "x", hidden)));

            assertThatThrownBy(() -> interactionService.createReport(reportRequest("COMMENT", 9L, "SPAM")))
                    .as("评论状态 %s 必须禁止举报", hidden)
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getCode())
                    .isEqualTo(40401);
        }
        verify(contentReportMapper, never()).insert(any(ContentReport.class));
    }

    // ------------------------------------------------ P1-10：全类型举报并发防重

    @Test
    void createReport_duplicatePendingRejected40901() {
        loginAsUser();
        when(articleInternalClient.getById(TARGET_ID))
                .thenReturn(Result.ok(article(TARGET_ID, TARGET_AUTHOR_ID, "Bad Post")));
        // FOR UPDATE 当前读命中在途 PENDING 举报
        when(contentReportMapper.lockInFlightReportIds(USER_ID, "ARTICLE", TARGET_ID)).thenReturn(List.of(1L));

        assertThatThrownBy(() -> interactionService.createReport(reportRequest("ARTICLE", TARGET_ID, "SPAM")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40901);
        verify(contentReportMapper, never()).insert(any(ContentReport.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void createReport_processingReportAlsoBlocksDuplicate() {
        // P1-10：PROCESSING 期间同样拒绝重复举报（此前仅拦截 PENDING）
        loginAsUser();
        when(articleInternalClient.getById(TARGET_ID))
                .thenReturn(Result.ok(article(TARGET_ID, TARGET_AUTHOR_ID, "Bad Post")));
        when(contentReportMapper.lockInFlightReportIds(USER_ID, "ARTICLE", TARGET_ID)).thenReturn(List.of(88L));

        assertThatThrownBy(() -> interactionService.createReport(reportRequest("ARTICLE", TARGET_ID, "SPAM")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40901);
        verify(contentReportMapper, never()).insert(any(ContentReport.class));
    }

    @Test
    void createReport_handledReportDoesNotBlockNewSubmission() {
        loginAsUser();
        when(articleInternalClient.getById(TARGET_ID))
                .thenReturn(Result.ok(article(TARGET_ID, TARGET_AUTHOR_ID, "Bad Post")));
        // 历史举报已 DISMISSED：FOR UPDATE 当前读不返回在途记录，放行新建
        when(contentReportMapper.lockInFlightReportIds(USER_ID, "ARTICLE", TARGET_ID)).thenReturn(List.of());
        when(contentReportMapper.insert(any(ContentReport.class))).thenReturn(1);
        stubUsersFound();

        interactionService.createReport(reportRequest("ARTICLE", TARGET_ID, "OTHER"));
        interactionService.createReport(reportRequest("ARTICLE", TARGET_ID, "OTHER"));

        verify(contentReportMapper, org.mockito.Mockito.times(2)).insert(any(ContentReport.class));
    }

    @Test
    void createReport_reasonDetailTruncatedTo500() {
        loginAsUser();
        when(articleInternalClient.getById(TARGET_ID))
                .thenReturn(Result.ok(article(TARGET_ID, TARGET_AUTHOR_ID, "Bad Post")));
        when(contentReportMapper.lockInFlightReportIds(USER_ID, "ARTICLE", TARGET_ID)).thenReturn(List.of());
        when(contentReportMapper.insert(any(ContentReport.class))).thenReturn(1);
        stubUsersFound();

        ReportCreateRequest request = reportRequest("ARTICLE", TARGET_ID, "OTHER");
        request.setReasonDetail("x".repeat(600));
        interactionService.createReport(request);

        verify(contentReportMapper).insert(reportCaptor.capture());
        assertThat(reportCaptor.getValue().getReasonDetail()).hasSize(500);
    }

    // ------------------------------------------------------------ 管理端

    @Test
    void adminReports_requiresAdmin() {
        assertThatThrownBy(() -> interactionService.adminReports(1, 10, null, null))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40101);
        loginAsUser();
        assertThatThrownBy(() -> interactionService.adminReports(1, 10, null, null))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40301);
        verifyNoInteractions(contentReportMapper);
    }

    @Test
    void adminReports_listsPendingReportsEnrichedWithNames() {
        loginAsAdmin();
        when(contentReportMapper.selectCount(any())).thenReturn(1L);
        when(contentReportMapper.selectList(any())).thenReturn(List.of(savedReport(11L, USER_ID, "ARTICLE", TARGET_AUTHOR_ID)));
        stubUsersFound();

        PageResult<ReportDTO> result = interactionService.adminReports(1, 10, "PENDING", "ARTICLE");

        assertThat(result.getTotal()).isEqualTo(1L);
        ReportDTO dto = result.getList().get(0);
        assertThat(dto.getId()).isEqualTo(11L);
        assertThat(dto.getReporterName()).isEqualTo("Bob");
        assertThat(dto.getTargetAuthorName()).isEqualTo("Alice");
        assertThat(dto.getStatus()).isEqualTo("PENDING");
    }

    @Test
    void adminReports_invalidStatus40001() {
        loginAsAdmin();

        assertThatThrownBy(() -> interactionService.adminReports(1, 10, "CLOSED", null))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
        assertThatThrownBy(() -> interactionService.adminReports(1, 10, null, "USER"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
    }

    @Test
    void adminReport_singleLookupEnriched() {
        loginAsAdmin();
        when(contentReportMapper.selectById(11L))
                .thenReturn(savedReport(11L, USER_ID, "COMMENT", TARGET_AUTHOR_ID));
        stubUsersFound();

        ReportDTO dto = interactionService.adminReport(11L);

        assertThat(dto.getId()).isEqualTo(11L);
        assertThat(dto.getReporterName()).isEqualTo("Bob");
        assertThat(dto.getTargetAuthorName()).isEqualTo("Alice");
    }

    @Test
    void adminReport_missing40401() {
        loginAsAdmin();
        when(contentReportMapper.selectById(99L)).thenReturn(null);

        assertThatThrownBy(() -> interactionService.adminReport(99L))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
    }

    // ------------------------------------------------------------ 处置

    @Test
    void handleReport_updatesFieldsAndPublishesReportHandled() {
        loginAsAdmin();
        ContentReport report = savedReport(11L, USER_ID, "ARTICLE", TARGET_AUTHOR_ID);
        when(contentReportMapper.selectById(11L)).thenReturn(report);
        when(contentReportMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        stubUsersFound();

        ReportHandleRequest request = new ReportHandleRequest();
        request.setStatus("RESOLVED");
        request.setHandleAction("TAKEDOWN_ARTICLE");
        request.setHandleNote("confirmed violation");
        ReportDTO dto = interactionService.handleReport(11L, request);

        verify(contentReportMapper).update(org.mockito.ArgumentMatchers.isNull(), any());

        verify(eventPublisher).publishHandled(reportEventCaptor.capture());
        ReportEvent event = reportEventCaptor.getValue();
        assertThat(event.getReportId()).isEqualTo(11L);
        assertThat(event.getReporterId()).isEqualTo(USER_ID);
        assertThat(event.getTargetType()).isEqualTo("ARTICLE");
        assertThat(event.getTargetId()).isEqualTo(TARGET_ID);
        assertThat(event.getStatus()).isEqualTo("RESOLVED");
        assertThat(event.getHandleAction()).isEqualTo("TAKEDOWN_ARTICLE");
        assertThat(event.getHandleNote()).isEqualTo("confirmed violation");
        assertThat(event.getOccurredAt()).isNotNull();

        assertThat(dto.getStatus()).isEqualTo("RESOLVED");
        assertThat(dto.getTargetTitle()).isEqualTo("snippet");
        assertThat(dto.getReporterName()).isEqualTo("Bob");
        assertThat(dto.getTargetAuthorName()).isEqualTo("Alice");
    }

    @Test
    void handleReport_concurrentAlreadyHandled_throws40901() {
        loginAsAdmin();
        ContentReport report = savedReport(11L, USER_ID, "ARTICLE", TARGET_AUTHOR_ID);
        when(contentReportMapper.selectById(11L)).thenReturn(report);
        when(contentReportMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(0);

        assertThatThrownBy(() -> interactionService.handleReport(11L, requestWithStatus("RESOLVED")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40901);
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void claimReport_atomicTransition_andConflictOnSecondAdmin() {
        loginAsAdmin();
        ContentReport report = savedReport(11L, USER_ID, "ARTICLE", TARGET_AUTHOR_ID);
        when(contentReportMapper.selectById(11L)).thenReturn(report);
        when(contentReportMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1, 0);
        stubUsersFound();

        ReportDTO claimed = interactionService.claimReport(11L, "tok-1");
        assertThat(claimed.getStatus()).isEqualTo("PROCESSING");
        assertThat(claimed.getClaimedAt()).isNotNull();

        assertThatThrownBy(() -> interactionService.claimReport(11L, "tok-2"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40901);
    }

    @Test
    void releaseReport_withToken_andAdminListProcessingFilter() {
        loginAsAdmin();
        when(contentReportMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        interactionService.releaseReport(11L, "tok-1");
        verify(contentReportMapper).update(org.mockito.ArgumentMatchers.isNull(), any());

        when(contentReportMapper.selectCount(any())).thenReturn(1L);
        when(contentReportMapper.selectList(any())).thenReturn(List.of(savedReport(11L, USER_ID, "ARTICLE", TARGET_AUTHOR_ID)));
        stubUsersFound();
        PageResult<ReportDTO> processing = interactionService.adminReports(1, 10, "PROCESSING", null);
        assertThat(processing.getTotal()).isEqualTo(1L);
    }

    @Test
    void handleReport_dismissedStatusSupported() {
        loginAsAdmin();
        ContentReport report = savedReport(11L, USER_ID, "COMMENT", TARGET_AUTHOR_ID);
        when(contentReportMapper.selectById(11L)).thenReturn(report);
        when(contentReportMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        stubUsersFound();

        ReportHandleRequest request = new ReportHandleRequest();
        request.setStatus("DISMISSED");
        request.setHandleAction("DISMISS");
        ReportDTO dto = interactionService.handleReport(11L, request);

        verify(eventPublisher).publishHandled(reportEventCaptor.capture());
        assertThat(reportEventCaptor.getValue().getStatus()).isEqualTo("DISMISSED");
        assertThat(dto.getStatus()).isEqualTo("DISMISSED");
    }

    @Test
    void handleReport_requiresAdmin() {
        assertThatThrownBy(() -> interactionService.handleReport(11L, new ReportHandleRequest()))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40101);
        loginAsUser();
        assertThatThrownBy(() -> interactionService.handleReport(11L, new ReportHandleRequest()))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40301);
        verifyNoInteractions(contentReportMapper, eventPublisher);
    }

    @Test
    void handleReport_missing40401() {
        loginAsAdmin();
        when(contentReportMapper.selectById(99L)).thenReturn(null);

        assertThatThrownBy(() -> interactionService.handleReport(99L, requestWithStatus("RESOLVED")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(contentReportMapper, never()).updateById(any(ContentReport.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void handleReport_invalidStatus40001() {
        loginAsAdmin();
        when(contentReportMapper.selectById(11L)).thenReturn(savedReport(11L, USER_ID, "ARTICLE", TARGET_AUTHOR_ID));

        assertThatThrownBy(() -> interactionService.handleReport(11L, requestWithStatus("CLOSED")))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
        assertThatThrownBy(() -> interactionService.handleReport(11L, requestWithStatus(null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
        verify(contentReportMapper, never()).updateById(any(ContentReport.class));
        verifyNoInteractions(eventPublisher);
    }

    private static ReportHandleRequest requestWithStatus(String status) {
        ReportHandleRequest request = new ReportHandleRequest();
        request.setStatus(status);
        return request;
    }
}
