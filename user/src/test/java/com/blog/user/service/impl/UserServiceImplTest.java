package com.blog.user.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.JwtUtil;
import com.blog.common.core.Result;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.dto.UserStatsDTO;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.InteractionInternalClient;
import com.blog.user.dto.AuthResponse;
import com.blog.user.dto.LoginRequest;
import com.blog.user.dto.RegisterRequest;
import com.blog.user.dto.UpdateMeRequest;
import com.blog.user.dto.UpdateRoleRequest;
import com.blog.user.dto.UserProfileDTO;
import com.blog.user.entity.User;
import com.blog.user.mapper.UserMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 纯 Mockito 单测（契约 v2.0 交付门槛第 2 条）：不连 MySQL / Redis / Nacos / 下游服务。
 * LambdaQueryWrapper 依赖 MP 的 TableInfo lambda 缓存，这里手动初始化。
 */
@ExtendWith(MockitoExtension.class)
class UserServiceImplTest {

    private static final String SECRET = "unit-test-only-k8x9P2mN4qR7vW1yZ3bC6fH0jL5tS8uD";
    private static final long TTL_MINUTES = 1440;

    @Mock
    private UserMapper userMapper;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private ArticleInternalClient articleInternalClient;
    @Mock
    private InteractionInternalClient interactionInternalClient;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private UserServiceImpl userService;

    @BeforeEach
    void setUp() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, User.class);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        userService = new UserServiceImpl(userMapper, passwordEncoder, redisTemplate,
                articleInternalClient, interactionInternalClient, SECRET, TTL_MINUTES);
    }

    private LoginRequest login(String username, String password) {
        LoginRequest req = new LoginRequest();
        req.setUsername(username);
        req.setPassword(password);
        return req;
    }

    private User user(long id, String role, String status) {
        User user = new User();
        user.setId(id);
        user.setUsername("user" + id);
        user.setPassword(passwordEncoder.encode("password123"));
        user.setRole(role);
        user.setStatus(status);
        return user;
    }

    // ---------- 注册 ----------

    @Test
    void register_duplicateUsername_throws40901() {
        when(userMapper.selectCount(any())).thenReturn(1L);
        RegisterRequest req = new RegisterRequest();
        req.setUsername("admin");
        req.setPassword("admin123");

        BizException e = assertThrows(BizException.class, () -> userService.register(req));

        assertEquals(ErrorCode.CONFLICT, e.getCode());
        assertEquals(UserServiceImpl.MSG_USERNAME_TAKEN, e.getMessage());
        verify(userMapper, never()).insert(any(User.class));
    }

    @Test
    void register_success_issuesTokenDefaultsRoleUserAndNickname() {
        when(userMapper.selectCount(any())).thenReturn(0L);
        when(userMapper.insert(any(User.class))).thenAnswer(inv -> {
            inv.getArgument(0, User.class).setId(99L);
            return 1;
        });
        RegisterRequest req = new RegisterRequest();
        req.setUsername("neo");
        req.setPassword("secret66");

        AuthResponse resp = userService.register(req);

        assertEquals("USER", resp.getUser().getRole());
        assertEquals(User.STATUS_ACTIVE, resp.getUser().getStatus());
        assertEquals("neo", resp.getUser().getNickname());
        assertEquals("neo", resp.getUser().getUsername());
        JwtUtil.JwtPayload payload = JwtUtil.parse(resp.getToken(), SECRET);
        assertEquals(99L, payload.uid());
        assertEquals("USER", payload.role());
        verify(userMapper).insert(any(User.class));
    }

    // ---------- 登录 ----------

    @Test
    void login_success_returnsTokenWithCorrectRole() {
        User alice = user(7L, "ADMIN", User.STATUS_ACTIVE);
        when(userMapper.selectOne(any())).thenReturn(alice);
        when(valueOperations.get(anyString())).thenReturn(null);

        AuthResponse resp = userService.login(login("alice", "password123"));

        assertNotNull(resp.getToken());
        assertEquals("ADMIN", resp.getUser().getRole());
        assertEquals(7L, resp.getUser().getId());
        JwtUtil.JwtPayload payload = JwtUtil.parse(resp.getToken(), SECRET);
        assertEquals(7L, payload.uid());
        assertEquals("user7", payload.username());
        assertEquals("ADMIN", payload.role());
        verify(redisTemplate).delete(UserServiceImpl.LOGIN_FAIL_KEY_PREFIX + "alice");
    }

    @Test
    void login_wrongPassword_throws40101WithUnifiedMessage() {
        when(userMapper.selectOne(any())).thenReturn(user(1L, "USER", User.STATUS_ACTIVE));
        when(valueOperations.get(anyString())).thenReturn(null);

        BizException e = assertThrows(BizException.class,
                () -> userService.login(login("bob", "wrong-pass")));

        assertEquals(ErrorCode.UNAUTHORIZED, e.getCode());
        assertEquals(UserServiceImpl.MSG_BAD_CREDENTIALS, e.getMessage());
    }

    @Test
    void login_userNotFound_same40101UnifiedMessage() {
        when(userMapper.selectOne(any())).thenReturn(null);
        when(valueOperations.get(anyString())).thenReturn(null);

        BizException e = assertThrows(BizException.class,
                () -> userService.login(login("ghost", "whatever")));

        assertEquals(ErrorCode.UNAUTHORIZED, e.getCode());
        assertEquals(UserServiceImpl.MSG_BAD_CREDENTIALS, e.getMessage());
    }

    @Test
    void login_failLimitReached_throws40101WithoutQueryingDb() {
        when(valueOperations.get(UserServiceImpl.LOGIN_FAIL_KEY_PREFIX + "carl")).thenReturn("5");

        BizException e = assertThrows(BizException.class,
                () -> userService.login(login("carl", "password123")));

        assertEquals(ErrorCode.UNAUTHORIZED, e.getCode());
        assertTrue(e.getMessage().contains("登录失败次数过多"));
        verify(userMapper, never()).selectOne(any());
    }

    /** 契约 v2.0 §3.1：封禁用户登录返回 40301 并附封禁原因。 */
    @Test
    void login_bannedUser_throws40301WithReason() {
        User banned = user(8L, "USER", User.STATUS_BANNED);
        banned.setBanReason("刷屏作弊");
        when(userMapper.selectOne(any())).thenReturn(banned);
        when(valueOperations.get(anyString())).thenReturn(null);

        BizException e = assertThrows(BizException.class,
                () -> userService.login(login("banned", "password123")));

        assertEquals(ErrorCode.FORBIDDEN, e.getCode());
        assertTrue(e.getMessage().contains("账号已被封禁"));
        assertTrue(e.getMessage().contains("刷屏作弊"));
        verify(redisTemplate, never()).delete(anyString());
    }

    // ---------- 资料修改 ----------

    @Test
    void updateMe_updatesOnlyProvidedFields() {
        User user = new User();
        user.setId(3L);
        user.setUsername("carol");
        user.setNickname("old-nick");
        user.setBio("old-bio");
        when(userMapper.selectById(3L)).thenReturn(user);

        UpdateMeRequest req = new UpdateMeRequest();
        req.setNickname("new-nick");
        // avatarUrl / bio 保持 null，不应被覆盖
        UserInfoDTO dto = userService.updateMe(3L, req);

        assertEquals("new-nick", dto.getNickname());
        assertEquals("old-bio", dto.getBio());
        verify(userMapper).update(org.mockito.ArgumentMatchers.isNull(), any());
        verify(userMapper, never()).updateById(any(User.class));
    }

    // ---------- 公开资料与个人主页聚合 ----------

    @Test
    void getPublicProfile_neverExposesBanFields() {
        User banned = user(6L, "USER", User.STATUS_BANNED);
        banned.setBanReason("广告营销");
        banned.setBannedAt(LocalDateTime.of(2026, 12, 1, 8, 0));
        when(userMapper.selectById(6L)).thenReturn(banned);

        UserInfoDTO dto = userService.getPublicProfile(6L);

        assertEquals(User.STATUS_BANNED, dto.getStatus());
        assertNull(dto.getBanReason(), "公开接口不得暴露 banReason");
        assertNull(dto.getBannedAt(), "公开接口不得暴露 bannedAt");
    }

    @Test
    void getUserProfile_aggregatesArticleAndInteractionStats() {
        User target = user(5L, "USER", User.STATUS_ACTIVE);
        target.setNickname("作者甲");
        when(userMapper.selectById(5L)).thenReturn(target);
        when(articleInternalClient.authorStats(5L)).thenReturn(Result.ok(new AuthorStatsDTO(
                5L, 12L, 3000L, 150L, 40L, 88L, 0L, 0L, false)));
        when(interactionInternalClient.batchAuthorStats(9L, List.of(5L))).thenReturn(Result.ok(Map.of(
                5L, new AuthorStatsDTO(5L, 0L, 0L, 0L, 0L, 0L, 66L, 3L, true))));

        UserProfileDTO profile = userService.getUserProfile(5L, 9L);

        assertEquals(5L, profile.getId());
        assertEquals("作者甲", profile.getNickname());
        assertEquals(12L, profile.getArticleCount());
        assertEquals(3000L, profile.getTotalViews());
        assertEquals(150L, profile.getTotalLikes());
        assertEquals(40L, profile.getTotalFavorites());
        assertEquals(88L, profile.getTotalComments());
        assertEquals(66L, profile.getFollowerCount());
        assertEquals(3L, profile.getFollowingCount());
        assertTrue(profile.getFollowed());
    }

    @Test
    void getUserProfile_anonymousViewer_followedDefaultsFalse() {
        when(userMapper.selectById(5L)).thenReturn(user(5L, "USER", User.STATUS_ACTIVE));
        when(articleInternalClient.authorStats(5L)).thenReturn(Result.ok(new AuthorStatsDTO(
                5L, 1L, 10L, 1L, 0L, 0L, 0L, 0L, false)));
        when(interactionInternalClient.batchAuthorStats(isNull(), eq(List.of(5L))))
                .thenReturn(Result.ok(Map.of(5L, new AuthorStatsDTO(
                        5L, 0L, 0L, 0L, 0L, 0L, 2L, 0L, null))));

        UserProfileDTO profile = userService.getUserProfile(5L, null);

        assertEquals(2L, profile.getFollowerCount());
        assertFalse(profile.getFollowed(), "匿名查看者 followed 应为 false");
    }

    /** 契约 v2.0 §3.1：下游异常时统计降级 0/false，主页基础资料仍返回。 */
    @Test
    void getUserProfile_downstreamFailure_degradesToZero() {
        when(userMapper.selectById(5L)).thenReturn(user(5L, "USER", User.STATUS_ACTIVE));
        when(articleInternalClient.authorStats(5L)).thenThrow(new RuntimeException("article-service down"));
        when(interactionInternalClient.batchAuthorStats(anyLong(), any()))
                .thenThrow(new RuntimeException("interaction-service down"));

        UserProfileDTO profile = userService.getUserProfile(5L, 9L);

        assertNotNull(profile);
        assertEquals(0L, profile.getArticleCount());
        assertEquals(0L, profile.getTotalViews());
        assertEquals(0L, profile.getTotalLikes());
        assertEquals(0L, profile.getTotalFavorites());
        assertEquals(0L, profile.getTotalComments());
        assertEquals(0L, profile.getFollowerCount());
        assertEquals(0L, profile.getFollowingCount());
        assertFalse(profile.getFollowed());
        assertEquals("user5", profile.getUsername(), "基础资料不受下游故障影响");
    }

    @Test
    void getUserProfile_missingUser_throws40401() {
        when(userMapper.selectById(404L)).thenReturn(null);

        BizException e = assertThrows(BizException.class, () -> userService.getUserProfile(404L, null));

        assertEquals(ErrorCode.NOT_FOUND, e.getCode());
    }

    // ---------- 管理端：列表 ----------

    @Test
    void adminList_invalidStatus_throws40001() {
        BizException e = assertThrows(BizException.class,
                () -> userService.adminList(1, 10, null, "DELETED"));

        assertEquals(ErrorCode.BAD_REQUEST, e.getCode());
        verify(userMapper, never()).selectList(any());
    }

    @Test
    void adminList_mapsDtos() {
        when(userMapper.selectCount(any())).thenReturn(1L);
        when(userMapper.selectList(any())).thenReturn(List.of(user(5L, "USER", User.STATUS_BANNED)));

        com.blog.common.core.PageResult<UserInfoDTO> page =
                userService.adminList(1, 10, null, User.STATUS_BANNED);

        assertEquals(1L, page.getTotal());
        assertEquals(User.STATUS_BANNED, page.getList().get(0).getStatus());
    }

    // ---------- 管理端：角色 ----------

    @Test
    void updateRole_invalidRole_throws40001() {
        UpdateRoleRequest req = new UpdateRoleRequest();
        req.setRole("SUPER_ADMIN");

        BizException e = assertThrows(BizException.class,
                () -> userService.updateRole(1L, req.getRole(), 999L));

        assertEquals(ErrorCode.BAD_REQUEST, e.getCode());
        verify(userMapper, never()).updateById(any(User.class));
    }

    /** 契约 v2.0 §3.1：禁止降级自己。 */
    @Test
    void updateRole_demoteSelf_throws40001() {
        BizException e = assertThrows(BizException.class,
                () -> userService.updateRole(7L, "USER", 7L));

        assertEquals(ErrorCode.BAD_REQUEST, e.getCode());
        assertTrue(e.getMessage().contains("不能降级自己"));
        verify(userMapper, never()).updateById(any(User.class));
    }

    /** 契约 v2.0 §3.1：禁止降级最后一个管理员（行锁 selectAdminIdsForUpdate）。 */
    @Test
    void updateRole_demoteLastAdmin_throws40001() {
        when(userMapper.selectByIdForUpdate(7L)).thenReturn(user(7L, "ADMIN", User.STATUS_ACTIVE));
        when(userMapper.selectAdminIdsForUpdate()).thenReturn(List.of(7L));

        BizException e = assertThrows(BizException.class,
                () -> userService.updateRole(7L, "USER", 999L));

        assertEquals(ErrorCode.BAD_REQUEST, e.getCode());
        assertTrue(e.getMessage().contains("最后一个管理员"));
        verify(userMapper, never()).update(isNull(), any());
    }

    @Test
    void updateRole_demoteAdminWithOtherAdmins_succeedsAndBumpsTokenVersion() {
        when(userMapper.selectByIdForUpdate(7L)).thenReturn(user(7L, "ADMIN", User.STATUS_ACTIVE));
        when(userMapper.selectAdminIdsForUpdate()).thenReturn(List.of(1L, 7L));
        when(userMapper.update(isNull(), any())).thenReturn(1);

        UserInfoDTO dto = userService.updateRole(7L, "USER", 999L);

        assertEquals("USER", dto.getRole());
        verify(userMapper).update(isNull(), any());
        verify(valueOperations).set(UserServiceImpl.AUTH_STATE_KEY_PREFIX + 7, "ACTIVE|USER|2|");
    }

    /** P1-3：封禁用户禁止提权为 ADMIN（业务预检，不触碰 DB 更新与 Redis）。 */
    @Test
    void updateRole_promoteBannedUserToAdmin_throws40001() {
        User banned = user(6L, "USER", User.STATUS_BANNED);
        when(userMapper.selectByIdForUpdate(6L)).thenReturn(banned);

        BizException e = assertThrows(BizException.class,
                () -> userService.updateRole(6L, "ADMIN", 999L));

        assertEquals(ErrorCode.BAD_REQUEST, e.getCode());
        assertTrue(e.getMessage().contains("封禁用户"));
        verify(userMapper, never()).update(isNull(), any());
        verify(valueOperations, never()).set(anyString(), anyString());
    }

    /** P1-3：updateRole / ban / unban 必须走 FOR UPDATE 行锁读取权威记录。 */
    @Test
    void adminMutations_useSelectByIdForUpdate_rowLock() throws Exception {
        String sql = UserMapper.class.getMethod("selectByIdForUpdate", long.class)
                .getAnnotation(org.apache.ibatis.annotations.Select.class).value()[0];
        assertTrue(sql.contains("FOR UPDATE"), "selectByIdForUpdate 必须带 FOR UPDATE 行锁: " + sql);
        assertTrue(sql.contains("deleted = 0"), "selectByIdForUpdate 必须过滤逻辑删除: " + sql);

        String adminIdsSql = UserMapper.class.getMethod("selectAdminIdsForUpdate")
                .getAnnotation(org.apache.ibatis.annotations.Select.class).value()[0];
        assertTrue(adminIdsSql.contains("status = 'ACTIVE'"),
                "selectAdminIdsForUpdate 必须过滤在任（ACTIVE）管理员: " + adminIdsSql);
        assertTrue(adminIdsSql.contains("FOR UPDATE"), "selectAdminIdsForUpdate 必须带 FOR UPDATE 行锁: " + adminIdsSql);
    }

    // ---------- 管理端：封禁/解封 ----------

    @Test
    void ban_setsStatusReasonAndWritesRedis() {
        when(userMapper.selectByIdForUpdate(5L)).thenReturn(user(5L, "USER", User.STATUS_ACTIVE));
        when(userMapper.update(isNull(), any())).thenReturn(1);

        UserInfoDTO dto = userService.ban(5L, "刷屏作弊", 1L);

        assertEquals(User.STATUS_BANNED, dto.getStatus());
        assertEquals("刷屏作弊", dto.getBanReason());
        assertNotNull(dto.getBannedAt());
        verify(userMapper).update(isNull(), any());
        verify(valueOperations).set(UserServiceImpl.AUTH_STATE_KEY_PREFIX + 5, "BANNED|USER|2|刷屏作弊");
        verify(valueOperations).set(UserServiceImpl.BANNED_KEY_PREFIX + 5, "刷屏作弊");
    }

    @Test
    void ban_blankReason_fallsBackToDefaultText() {
        when(userMapper.selectByIdForUpdate(5L)).thenReturn(user(5L, "USER", User.STATUS_ACTIVE));
        when(userMapper.update(isNull(), any())).thenReturn(1);

        UserInfoDTO dto = userService.ban(5L, "  ", 1L);

        assertEquals(UserServiceImpl.DEFAULT_BAN_REASON, dto.getBanReason());
        verify(valueOperations).set(UserServiceImpl.BANNED_KEY_PREFIX + 5,
                UserServiceImpl.DEFAULT_BAN_REASON);
    }

    @Test
    void ban_alreadyBanned_isIdempotent() {
        User already = user(5L, "USER", User.STATUS_BANNED);
        already.setBanReason("历史违规");
        already.setTokenVersion(3);
        when(userMapper.selectByIdForUpdate(5L)).thenReturn(already);

        UserInfoDTO dto = userService.ban(5L, "重复触发", 1L);

        assertEquals(User.STATUS_BANNED, dto.getStatus());
        verify(userMapper, never()).update(isNull(), any());
        verify(valueOperations).set(UserServiceImpl.AUTH_STATE_KEY_PREFIX + 5, "BANNED|USER|3|历史违规");
    }

    @Test
    void ban_self_throws40001_withoutDbOrRedisWrite() {
        BizException e = assertThrows(BizException.class, () -> userService.ban(1L, "作弊", 1L));

        assertEquals(ErrorCode.BAD_REQUEST, e.getCode());
        assertTrue(e.getMessage().contains("不能封禁自己"));
        verify(userMapper, never()).updateById(any(User.class));
        verify(valueOperations, never()).set(anyString(), anyString());
    }

    @Test
    void ban_adminTarget_throws40001() {
        when(userMapper.selectByIdForUpdate(7L)).thenReturn(user(7L, "ADMIN", User.STATUS_ACTIVE));

        BizException e = assertThrows(BizException.class, () -> userService.ban(7L, "夺权", 1L));

        assertEquals(ErrorCode.BAD_REQUEST, e.getCode());
        assertTrue(e.getMessage().contains("不能封禁管理员"));
        verify(userMapper, never()).updateById(any(User.class));
    }

    @Test
    void ban_missingUser_throws40401() {
        when(userMapper.selectByIdForUpdate(404L)).thenReturn(null);

        BizException e = assertThrows(BizException.class, () -> userService.ban(404L, "x", 1L));

        assertEquals(ErrorCode.NOT_FOUND, e.getCode());
    }

    /** SEC-03：Redis 写入失败必须抛 50001（由事务回滚），杜绝 DB 与网关封禁态分裂。 */
    @Test
    void ban_redisFailure_throws50001ToRollback() {
        when(userMapper.selectByIdForUpdate(5L)).thenReturn(user(5L, "USER", User.STATUS_ACTIVE));
        when(userMapper.update(isNull(), any())).thenReturn(1);
        doThrow(new RuntimeException("redis down"))
                .when(valueOperations).set(anyString(), anyString());

        BizException e = assertThrows(BizException.class, () -> userService.ban(5L, "违规", 1L));

        assertEquals(ErrorCode.SERVER_ERROR, e.getCode());
    }

    @Test
    void unban_clearsFieldsAndDeletesRedisKey() {
        User banned = user(5L, "USER", User.STATUS_BANNED);
        banned.setBanReason("刷屏");
        banned.setBannedAt(LocalDateTime.now());
        banned.setTokenVersion(2);
        when(userMapper.selectByIdForUpdate(5L)).thenReturn(banned);

        UserInfoDTO dto = userService.unban(5L);

        assertEquals(User.STATUS_ACTIVE, dto.getStatus());
        assertNull(dto.getBanReason());
        assertNull(dto.getBannedAt());
        verify(userMapper).update(isNull(), any());
        verify(valueOperations).set(UserServiceImpl.AUTH_STATE_KEY_PREFIX + 5, "ACTIVE|USER|2|");
        verify(redisTemplate).delete(UserServiceImpl.BANNED_KEY_PREFIX + 5);
    }

    @Test
    void internalAuthState_returnsAuthoritativeStateAndBackfillsRedis() {
        User u = user(5L, "USER", User.STATUS_BANNED);
        u.setTokenVersion(4);
        u.setBanReason("恶意引流");
        when(userMapper.selectById(5L)).thenReturn(u);

        com.blog.contract.dto.UserAuthStateDTO state = userService.internalAuthState(5L);

        assertEquals(5L, state.getUserId());
        assertEquals(User.STATUS_BANNED, state.getStatus());
        assertEquals("USER", state.getRole());
        assertEquals(4, state.getTokenVersion());
        assertEquals("恶意引流", state.getBanReason());
        verify(valueOperations).setIfAbsent(UserServiceImpl.AUTH_STATE_KEY_PREFIX + 5, "BANNED|USER|4|恶意引流");
    }

    @Test
    void unban_missingUser_throws40401() {
        when(userMapper.selectByIdForUpdate(404L)).thenReturn(null);

        BizException e = assertThrows(BizException.class, () -> userService.unban(404L));

        assertEquals(ErrorCode.NOT_FOUND, e.getCode());
    }

    // ---------- 内部 Feign ----------

    @Test
    void internalBatch_mapsUsersById_andIgnoresMissingIds() {
        // 查询入参原样透传（含不存在的 404），缺失 id 不会出现在返回映射中
        when(userMapper.selectBatchIds(List.of(1L, 2L, 404L))).thenReturn(List.of(
                user(1L, "USER", User.STATUS_ACTIVE), user(2L, "USER", User.STATUS_BANNED)));

        Map<Long, UserInfoDTO> result = userService.internalBatch(List.of(1L, 2L, 404L));

        assertEquals(2, result.size());
        assertEquals("user1", result.get(1L).getUsername());
        assertEquals(User.STATUS_BANNED, result.get(2L).getStatus());
    }

    @Test
    void internalBatch_emptyOrNullInput_returnsEmptyMap() {
        assertEquals(Map.of(), userService.internalBatch(List.of()));
        assertEquals(Map.of(), userService.internalBatch(null));
        // Arrays.asList 允许 null 元素：全 null 输入同样短路为空映射
        assertEquals(Map.of(), userService.internalBatch(java.util.Arrays.asList(null, null)));
        verify(userMapper, never()).selectBatchIds(any());
    }

    @Test
    void internalBatch_oversizedInput_throws40001() {
        List<Long> ids = new java.util.ArrayList<>();
        for (long i = 0; i <= UserServiceImpl.BATCH_MAX_IDS; i++) {
            ids.add(i);
        }

        BizException e = assertThrows(BizException.class, () -> userService.internalBatch(ids));

        assertEquals(ErrorCode.BAD_REQUEST, e.getCode());
        verify(userMapper, never()).selectBatchIds(any());
    }

    @Test
    void internalAllUserIds_returnsOnlyUserRoleIds() {
        User u1 = new User();
        u1.setId(2L);
        u1.setRole("USER");
        User u2 = new User();
        u2.setId(5L);
        u2.setRole("USER");
        when(userMapper.selectList(any())).thenReturn(List.of(u1, u2));

        List<Long> ids = userService.internalAllUserIds();

        assertEquals(List.of(2L, 5L), ids);
    }

    @Test
    void internalGetById_missingUser_throws40401() {
        when(userMapper.selectById(eq(404L))).thenReturn(null);

        BizException e = assertThrows(BizException.class, () -> userService.internalGetById(404L));

        assertEquals(ErrorCode.NOT_FOUND, e.getCode());
    }

    @Test
    void internalStats_countsTotalBannedAndNew7d() {
        when(userMapper.selectCount(any())).thenReturn(100L, 4L, 12L);

        UserStatsDTO stats = userService.internalStats();

        assertEquals(100L, stats.getTotalUsers());
        assertEquals(4L, stats.getBannedUsers());
        assertEquals(12L, stats.getNewUsers7d());
    }

    // ---------- DTO 安全 ----------

    @Test
    void toDTO_neverLeaksPassword() throws Exception {
        User user = new User();
        user.setId(3L);
        user.setUsername("carol");
        user.setPassword("should-not-leak");
        user.setRole("USER");
        when(userMapper.selectById(3L)).thenReturn(user);

        UserInfoDTO result = userService.getPublicProfile(3L);

        assertNotNull(result);
        assertEquals("carol", result.getUsername());
        // 契约 DTO 本身没有 password 字段（编译期即保证不外泄）
        assertTrue(java.util.Arrays.stream(UserInfoDTO.class.getDeclaredFields())
                .noneMatch(f -> f.getName().toLowerCase().contains("password")));
    }
}
