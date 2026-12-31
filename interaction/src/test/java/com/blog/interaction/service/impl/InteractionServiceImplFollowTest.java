package com.blog.interaction.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.common.core.BizException;
import com.blog.common.core.PageResult;
import com.blog.common.core.Result;
import com.blog.common.core.UserContext;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.CommentInternalClient;
import com.blog.contract.feign.UserClient;
import com.blog.interaction.dto.FollowUserDTO;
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
import org.springframework.dao.DuplicateKeyException;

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

/** 关注/取关/粉丝关注列表/作者统计的纯 Mockito 单测（不连 MySQL/MQ/Feign）。 */
@ExtendWith(MockitoExtension.class)
class InteractionServiceImplFollowTest {

    private static final long USER_ID = 7L;
    private static final long TARGET_ID = 5L;
    private static final long ADMIN_ID = 1L;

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
    private ArgumentCaptor<UserFollow> followCaptor;
    @Captor
    private ArgumentCaptor<InteractionEvent> eventCaptor;

    private InteractionServiceImpl interactionService;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        assistant.setCurrentNamespace("com.blog.interaction.mapper.UserFollowMapper");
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

    private static UserFollow followRow(long followerId, long followingId, LocalDateTime at) {
        UserFollow row = new UserFollow();
        row.setFollowerId(followerId);
        row.setFollowingId(followingId);
        row.setCreatedAt(at);
        return row;
    }

    private static UserInfoDTO user(long id, String username, String nickname) {
        UserInfoDTO dto = new UserInfoDTO();
        dto.setId(id);
        dto.setUsername(username);
        dto.setNickname(nickname);
        dto.setAvatarUrl("http://img/" + id + ".png");
        dto.setBio("bio-" + id);
        dto.setStatus("ACTIVE");
        return dto;
    }

    /** authorStats 内部 selectCount 依次为：粉丝数(following_id=target)、关注数(follower_id=target)、查看者 followed。 */
    private void stubAuthorStatsCounts(long followerCount, long followingCount, long viewerFollowed) {
        when(userFollowMapper.selectCount(any())).thenReturn(followerCount, followingCount, viewerFollowed);
    }

    /**
     * 列表查询按调用次序返回：实现先查分页行、再查"查看者已关注子集"，
     * 以调用次序区分两次 selectList，避免依赖 MyBatis-Plus wrapper 内部参数编码细节。
     */
    private void stubFollowListSequence(List<UserFollow> pageRows, List<UserFollow> viewerRows) {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        when(userFollowMapper.selectList(any())).thenAnswer(inv ->
                calls.incrementAndGet() == 1 ? pageRows : viewerRows);
    }

    // ------------------------------------------------------------ 关注

    @Test
    void follow_insertsRelationAndPublishesFollowedEvent() {
        loginAsUser();
        when(userClient.getById(TARGET_ID)).thenReturn(Result.ok(user(TARGET_ID, "alice", "Alice")));
        when(userFollowMapper.insert(any(UserFollow.class))).thenReturn(1);
        stubAuthorStatsCounts(3L, 2L, 1L);

        AuthorStatsDTO stats = interactionService.follow(TARGET_ID);

        verify(userFollowMapper).insert(followCaptor.capture());
        assertThat(followCaptor.getValue().getFollowerId()).isEqualTo(USER_ID);
        assertThat(followCaptor.getValue().getFollowingId()).isEqualTo(TARGET_ID);
        assertThat(followCaptor.getValue().getCreatedAt()).isNotNull();

        verify(eventPublisher).publish(eventCaptor.capture());
        InteractionEvent event = eventCaptor.getValue();
        assertThat(event.getAction()).isEqualTo(InteractionEvent.Action.FOLLOWED);
        assertThat(event.getActorId()).isEqualTo(USER_ID);
        assertThat(event.getActorName()).isEqualTo("bob");
        assertThat(event.getTargetUserId()).isEqualTo(TARGET_ID);
        assertThat(event.getArticleId()).isNull();
        assertThat(event.getCurrentCount()).isNull();

        assertThat(stats.getFollowerCount()).isEqualTo(3L);
        assertThat(stats.getFollowingCount()).isEqualTo(2L);
        assertThat(stats.getFollowed()).isTrue();
    }

    @Test
    void follow_selfRejected40001() {
        loginAsUser();

        assertThatThrownBy(() -> interactionService.follow(USER_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40001);
        verifyNoInteractions(userClient, userFollowMapper, eventPublisher);
    }

    @Test
    void follow_requiresLogin40101() {
        assertThatThrownBy(() -> interactionService.follow(TARGET_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40101);
        verifyNoInteractions(userFollowMapper, eventPublisher);
    }

    @Test
    void follow_missingTargetUser40401() {
        loginAsUser();
        when(userClient.getById(TARGET_ID)).thenReturn(Result.fail(40401, "用户不存在"));

        assertThatThrownBy(() -> interactionService.follow(TARGET_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40401);
        verify(userFollowMapper, never()).insert(any(UserFollow.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void follow_bannedTargetUser40301_withoutUnlockingStrangerSession() {
        // P1-10：禁关注封禁用户，复用 DmUserValidator，返回 40301 且不解锁陌生人会话
        loginAsUser();
        UserInfoDTO banned = user(TARGET_ID, "alice", "Alice");
        banned.setStatus("BANNED");
        when(userClient.getById(TARGET_ID)).thenReturn(Result.ok(banned));

        assertThatThrownBy(() -> interactionService.follow(TARGET_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40301);
        verify(userFollowMapper, never()).insert(any(UserFollow.class));
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void follow_userServiceUnavailable_failsClosedWith50001() {
        // P1-10：权威状态不可确认必须 fail-closed 50001，绝不吞并成 40401 放行或误报不存在
        loginAsUser();
        when(userClient.getById(TARGET_ID)).thenThrow(new RuntimeException("connect refused"));

        assertThatThrownBy(() -> interactionService.follow(TARGET_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(50001);
        verify(userFollowMapper, never()).insert(any(UserFollow.class));
    }

    @Test
    void follow_unknownUserStatus_failsClosedWith50001() {
        loginAsUser();
        UserInfoDTO weird = user(TARGET_ID, "alice", "Alice");
        weird.setStatus("SUSPENDED");
        when(userClient.getById(TARGET_ID)).thenReturn(Result.ok(weird));

        assertThatThrownBy(() -> interactionService.follow(TARGET_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(50001);
        verify(userFollowMapper, never()).insert(any(UserFollow.class));
    }

    @Test
    void follow_duplicateKeyIsIdempotentAndSkipsEvent() {
        loginAsUser();
        when(userClient.getById(TARGET_ID)).thenReturn(Result.ok(user(TARGET_ID, "alice", "Alice")));
        when(userFollowMapper.insert(any(UserFollow.class)))
                .thenThrow(new DuplicateKeyException("uk_follower_following"));
        stubAuthorStatsCounts(3L, 2L, 1L);

        AuthorStatsDTO stats = interactionService.follow(TARGET_ID);

        verifyNoInteractions(eventPublisher);
        assertThat(stats.getFollowed()).isTrue();
        assertThat(stats.getFollowerCount()).isEqualTo(3L);
    }

    // ------------------------------------------------------------ 取关

    @Test
    void unfollow_deletesRelationAndPublishesUnfollowedEvent() {
        loginAsUser();
        when(userFollowMapper.delete(any())).thenReturn(1);
        stubAuthorStatsCounts(2L, 1L, 0L);

        AuthorStatsDTO stats = interactionService.unfollow(TARGET_ID);

        verify(eventPublisher).publish(eventCaptor.capture());
        InteractionEvent event = eventCaptor.getValue();
        assertThat(event.getAction()).isEqualTo(InteractionEvent.Action.UNFOLLOWED);
        assertThat(event.getActorId()).isEqualTo(USER_ID);
        assertThat(event.getTargetUserId()).isEqualTo(TARGET_ID);
        assertThat(stats.getFollowed()).isFalse();
    }

    @Test
    void unfollow_withoutRelationIsSilentNoEvent() {
        loginAsUser();
        when(userFollowMapper.delete(any())).thenReturn(0);
        stubAuthorStatsCounts(2L, 1L, 0L);

        AuthorStatsDTO stats = interactionService.unfollow(TARGET_ID);

        verifyNoInteractions(eventPublisher);
        assertThat(stats.getFollowed()).isFalse();
    }

    @Test
    void unfollow_requiresLogin40101() {
        assertThatThrownBy(() -> interactionService.unfollow(TARGET_ID))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(40101);
        verifyNoInteractions(userFollowMapper, eventPublisher);
    }

    // ------------------------------------------------------------ 粉丝列表

    @Test
    void followers_listsEntryUsersWithViewerFollowedState() {
        // 查看者 admin(1) 浏览作者 5 的粉丝页：粉丝为 7、8，其中 admin 已关注 7
        loginAsAdmin();
        LocalDateTime followedAt7 = LocalDateTime.of(2026, 1, 1, 10, 0);
        LocalDateTime followedAt8 = LocalDateTime.of(2026, 1, 2, 10, 0);
        when(userFollowMapper.selectCount(any())).thenReturn(2L);
        stubFollowListSequence(
                List.of(followRow(USER_ID, TARGET_ID, followedAt7), followRow(8L, TARGET_ID, followedAt8)),
                // 查看者已关注子集：admin 已关注 7
                List.of(followRow(ADMIN_ID, USER_ID, followedAt7)));
        when(userClient.batchGetByIds(anyList())).thenReturn(Result.ok(Map.of(
                USER_ID, user(USER_ID, "bob", "Bob"),
                8L, user(8L, "carol", "Carol"))));

        PageResult<FollowUserDTO> result = interactionService.followers(TARGET_ID, 1, 10);

        assertThat(result.getTotal()).isEqualTo(2L);
        assertThat(result.getList()).hasSize(2);
        FollowUserDTO first = result.getList().get(0);
        assertThat(first.getUserId()).isEqualTo(USER_ID);
        assertThat(first.getUsername()).isEqualTo("bob");
        assertThat(first.getNickname()).isEqualTo("Bob");
        assertThat(first.getAvatarUrl()).isEqualTo("http://img/7.png");
        assertThat(first.getBio()).isEqualTo("bio-7");
        assertThat(first.getFollowed()).isTrue();
        assertThat(first.getFollowedAt()).isEqualTo(followedAt7);
        FollowUserDTO second = result.getList().get(1);
        assertThat(second.getUserId()).isEqualTo(8L);
        assertThat(second.getFollowed()).isFalse();
        assertThat(second.getFollowedAt()).isEqualTo(followedAt8);
    }

    @Test
    void followers_anonymousViewerSeesFollowedFalse() {
        when(userFollowMapper.selectCount(any())).thenReturn(1L);
        when(userFollowMapper.selectList(any())).thenReturn(List.of(followRow(USER_ID, TARGET_ID, LocalDateTime.now())));
        when(userClient.batchGetByIds(anyList())).thenReturn(Result.ok(Map.of(USER_ID, user(USER_ID, "bob", "Bob"))));

        PageResult<FollowUserDTO> result = interactionService.followers(TARGET_ID, 1, 10);

        assertThat(result.getList()).hasSize(1);
        assertThat(result.getList().get(0).getFollowed()).isFalse();
    }

    @Test
    void followers_userServiceDownDegradesToNullProfiles() {
        loginAsAdmin();
        when(userFollowMapper.selectCount(any())).thenReturn(1L);
        when(userFollowMapper.selectList(any())).thenReturn(List.of(followRow(USER_ID, TARGET_ID, LocalDateTime.now())));
        when(userClient.batchGetByIds(anyList())).thenThrow(new RuntimeException("down"));

        PageResult<FollowUserDTO> result = interactionService.followers(TARGET_ID, 1, 10);

        assertThat(result.getList()).hasSize(1);
        FollowUserDTO row = result.getList().get(0);
        assertThat(row.getUserId()).isEqualTo(USER_ID);
        assertThat(row.getUsername()).isNull();
        assertThat(row.getFollowed()).isFalse();
    }

    // ------------------------------------------------------------ 关注列表

    @Test
    void following_listsFollowedUsersWithViewerFollowedState() {
        // 查看者 admin 浏览作者 5 的关注页：作者关注 7、8，其中 admin 已关注 8
        loginAsAdmin();
        LocalDateTime at7 = LocalDateTime.of(2026, 1, 1, 10, 0);
        LocalDateTime at8 = LocalDateTime.of(2026, 1, 2, 10, 0);
        when(userFollowMapper.selectCount(any())).thenReturn(2L);
        stubFollowListSequence(
                List.of(followRow(TARGET_ID, USER_ID, at7), followRow(TARGET_ID, 8L, at8)),
                // 查看者已关注子集：admin 已关注 8
                List.of(followRow(ADMIN_ID, 8L, LocalDateTime.now())));
        when(userClient.batchGetByIds(anyList())).thenReturn(Result.ok(Map.of(
                USER_ID, user(USER_ID, "bob", "Bob"),
                8L, user(8L, "carol", "Carol"))));

        PageResult<FollowUserDTO> result = interactionService.following(TARGET_ID, 1, 10);

        assertThat(result.getTotal()).isEqualTo(2L);
        assertThat(result.getList()).extracting(FollowUserDTO::getUserId).containsExactly(USER_ID, 8L);
        assertThat(result.getList().get(0).getFollowed()).isFalse();
        assertThat(result.getList().get(0).getFollowedAt()).isEqualTo(at7);
        assertThat(result.getList().get(1).getFollowed()).isTrue();
        assertThat(result.getList().get(1).getFollowedAt()).isEqualTo(at8);
    }

    // ------------------------------------------------------------ 作者统计

    @Test
    void authorStats_returnsFollowerFollowingAndViewerFollowed() {
        loginAsUser();
        stubAuthorStatsCounts(12L, 3L, 1L);

        AuthorStatsDTO stats = interactionService.authorStats(TARGET_ID);

        assertThat(stats.getUserId()).isEqualTo(TARGET_ID);
        assertThat(stats.getFollowerCount()).isEqualTo(12L);
        assertThat(stats.getFollowingCount()).isEqualTo(3L);
        assertThat(stats.getFollowed()).isTrue();
    }

    @Test
    void authorStats_anonymousViewerFollowedFalse() {
        when(userFollowMapper.selectCount(any())).thenReturn(12L, 3L);

        AuthorStatsDTO stats = interactionService.authorStats(TARGET_ID);

        assertThat(stats.getFollowerCount()).isEqualTo(12L);
        assertThat(stats.getFollowingCount()).isEqualTo(3L);
        assertThat(stats.getFollowed()).isFalse();
    }
}
