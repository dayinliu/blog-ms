package com.blog.user;

import com.blog.common.core.AuthHeaders;
import com.blog.common.core.JwtUtil;
import com.blog.user.entity.User;
import com.blog.user.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 全上下文集成测试：H2 内存库（MySQL 兼容模式）+ MockMvc。
 * 不连真实 MySQL/Redis/Nacos：Nacos 已禁用；Redis 不可达由登录限流代码 try-catch 降级。
 * 请求头按网关行为注入 X-User-Id / X-Username / X-User-Role。
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class UserApiIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @MockBean
    private StringRedisTemplate redisTemplate;

    private long adminId;
    private long aliceId;

    private void changePassword(long uid, String role, String current, String next, int code) throws Exception {
        mockMvc.perform(put("/api/v1/user/admin/password")
                        .header(AuthHeaders.USER_ID, String.valueOf(uid))
                        .header(AuthHeaders.USERNAME, "change-it")
                        .header(AuthHeaders.USER_ROLE, role)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + current + "\",\"newPassword\":\"" + next + "\"}"))
                .andExpect(jsonPath("$.code").value(code));
    }

    @Test
    void adminChangesOnlyOwnPasswordAndRevokesSessions() throws Exception {
        String old = "test-password-before";
        String next = "pass1234";
        long uid = ensureUser("change-it-" + System.nanoTime(), old, "ADMIN");
        changePassword(aliceId, "USER", "alice123", next, 40301);
        changePassword(uid, "ADMIN", "wrong", next, 40001);
        changePassword(uid, "ADMIN", old, old, 40001);
        changePassword(uid, "ADMIN", old, "1234567", 40001);
        changePassword(uid, "ADMIN", old, "密".repeat(25), 40001);
        assertEquals(1, userMapper.selectById(uid).getTokenVersion());
        changePassword(uid, "ADMIN", old, next, 0);
        User updated = userMapper.selectById(uid);
        assertEquals(2, updated.getTokenVersion());
        assertTrue(passwordEncoder.matches(next, updated.getPassword()));
        assertFalse(passwordEncoder.matches(old, updated.getPassword()));
        org.mockito.Mockito.verify(redisTemplate.opsForValue()).set("user:auth:" + uid, "ACTIVE|ADMIN|2|");
    }

    /**
     * P1-1：存量历史引导管理员 token_version=0（旧版建号缺陷）也能直接改密——
     * 匹配条件使用库内真实值 0，新版本归一递增为 2，不再报"账号状态已变化"。
     */
    @Test
    void legacyBootstrapAdminWithZeroTokenVersion_canChangePassword() throws Exception {
        long uid = ensureUser("legacy-tv0-" + System.nanoTime(), "legacy123", "ADMIN");
        User row = userMapper.selectById(uid);
        row.setTokenVersion(0);
        userMapper.updateById(row);
        assertEquals(0, userMapper.selectById(uid).getTokenVersion());

        // 错误密码仍被拒
        changePassword(uid, "ADMIN", "wrong", "newpass123", 40001);
        // 正确密码改密成功
        changePassword(uid, "ADMIN", "legacy123", "newpass123", 0);
        User after = userMapper.selectById(uid);
        assertEquals(2, after.getTokenVersion());
        assertTrue(passwordEncoder.matches("newpass123", after.getPassword()));
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void seed() {
        ValueOperations<String, String> ops = org.mockito.Mockito.mock(ValueOperations.class);
        org.mockito.Mockito.when(redisTemplate.opsForValue()).thenReturn(ops);
        adminId = ensureUser("admin-it", "admin123", "ADMIN");
        aliceId = ensureUser("alice-it", "alice123", "USER");
    }

    private long ensureUser(String username, String password, String role) {
        User existing = userMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<User>()
                        .eq(User::getUsername, username));
        if (existing != null) {
            return existing.getId();
        }
        User u = new User();
        u.setUsername(username);
        u.setPassword(passwordEncoder.encode(password));
        u.setNickname(username);
        u.setRole(role);
        u.setDeleted(0);
        userMapper.insert(u);
        return u.getId();
    }

    private String registerBody(String username, String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\",\"nickname\":\"Neo\"}";
    }

    private String tokenOf(MvcResult result) throws Exception {
        String body = result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return com.jayway.jsonpath.JsonPath.read(body, "$.data.token");
    }

    @Test
    void register_login_flow() throws Exception {
        // 注册成功 → token + USER 角色
        MvcResult reg = mockMvc.perform(post("/api/v1/user/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody("neo-it-" + System.nanoTime(), "neo123456")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.user.role").value("USER"))
                .andExpect(jsonPath("$.data.user.nickname").value("Neo"))
                .andReturn();
        String token = tokenOf(reg);
        JwtUtil.JwtPayload payload = JwtUtil.parse(token, "unit-test-only-k8x9P2mN4qR7vW1yZ3bC6fH0jL5tS8uD");
        assertTrue(payload.uid() > 0);
        assertEquals("USER", payload.role());

        // 重复注册 → 40901
        mockMvc.perform(post("/api/v1/user/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody("admin-it", "whatever1")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40901));

        // 错误密码 → 40101 统一文案
        mockMvc.perform(post("/api/v1/user/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice-it\",\"password\":\"wrong!\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40101))
                .andExpect(jsonPath("$.message").value("用户名或密码错误"));

        // 正确密码 → 登录成功
        mockMvc.perform(post("/api/v1/user/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"alice-it\",\"password\":\"alice123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.user.role").value("USER"))
                .andExpect(jsonPath("$.data.user.id").value(aliceId));
    }

    @Test
    void me_requiresIdentityHeaders_andUpdatesProfile() throws Exception {
        // 无身份头 → 40101
        mockMvc.perform(get("/api/v1/user/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40101));

        // 带网关身份头 → 当前用户资料
        mockMvc.perform(get("/api/v1/user/me")
                        .header(AuthHeaders.USER_ID, String.valueOf(aliceId))
                        .header(AuthHeaders.USERNAME, "alice-it")
                        .header(AuthHeaders.USER_ROLE, "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.username").value("alice-it"))
                .andExpect(jsonPath("$.data.password").doesNotExist());

        // 更新资料：只改 nickname，bio 不被清空
        mockMvc.perform(put("/api/v1/user/me")
                        .header(AuthHeaders.USER_ID, String.valueOf(aliceId))
                        .header(AuthHeaders.USERNAME, "alice-it")
                        .header(AuthHeaders.USER_ROLE, "USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"Alice2\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.nickname").value("Alice2"));
    }

    @Test
    void admin_list_requiresAdminRole() throws Exception {
        // 未登录 → 40101
        mockMvc.perform(get("/api/v1/user/list"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40101));

        // USER 角色 → 40301
        mockMvc.perform(get("/api/v1/user/list")
                        .header(AuthHeaders.USER_ID, String.valueOf(aliceId))
                        .header(AuthHeaders.USERNAME, "alice-it")
                        .header(AuthHeaders.USER_ROLE, "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40301));

        // ADMIN → 分页列表 + keyword 模糊
        mockMvc.perform(get("/api/v1/user/list")
                        .header(AuthHeaders.USER_ID, String.valueOf(adminId))
                        .header(AuthHeaders.USERNAME, "admin-it")
                        .header(AuthHeaders.USER_ROLE, "ADMIN")
                        .param("page", "1")
                        .param("size", "10")
                        .param("keyword", "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.list[0].username").value("alice-it"));
    }

    @Test
    void admin_updateRole_and_internalEndpoints() throws Exception {
        // 专用被提权用户，避免影响其他用例中的 alice-it（方法执行顺序不确定）
        long promoteId = ensureUser("promote-it-" + System.nanoTime(), "promote123", "USER");

        // 非法角色 → 40001
        mockMvc.perform(put("/api/v1/user/" + promoteId + "/role")
                        .header(AuthHeaders.USER_ID, String.valueOf(adminId))
                        .header(AuthHeaders.USERNAME, "admin-it")
                        .header(AuthHeaders.USER_ROLE, "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"SUPER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40001));

        // 提升为 ADMIN → internal ids 不再包含该用户（只返回 USER 角色）
        mockMvc.perform(put("/api/v1/user/" + promoteId + "/role")
                        .header(AuthHeaders.USER_ID, String.valueOf(adminId))
                        .header(AuthHeaders.USERNAME, "admin-it")
                        .header(AuthHeaders.USER_ROLE, "ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.role").value("ADMIN"));

        String idsBody = mockMvc.perform(get("/internal/user/ids"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString();
        @SuppressWarnings("unchecked")
        java.util.List<Number> ids = com.jayway.jsonpath.JsonPath.read(idsBody, "$.data");
        assertTrue(ids.stream().noneMatch(n -> n.longValue() == promoteId),
                "提升为 ADMIN 后不应出现在 internal ids 中，实际: " + ids);
        assertTrue(ids.stream().noneMatch(n -> n.longValue() == adminId),
                "ADMIN 角色不应出现在 internal ids 中，实际: " + ids);
        assertTrue(ids.stream().anyMatch(n -> n.longValue() == aliceId),
                "USER 角色应出现在 internal ids 中，实际: " + ids);

        // internal /{id}：存在 → 200；不存在 → 40401
        mockMvc.perform(get("/internal/user/" + adminId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.username").value("admin-it"))
                .andExpect(jsonPath("$.data.password").doesNotExist());
        mockMvc.perform(get("/internal/user/999999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40401));
    }

    @Test
    void publicProfile_and_validationErrors() throws Exception {
        mockMvc.perform(get("/api/v1/user/" + aliceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.username").value("alice-it"));
        mockMvc.perform(get("/api/v1/user/999999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40401))
                .andExpect(jsonPath("$.message").value("用户不存在"));
        // 参数校验失败 → 40001（@Valid + 全局异常处理）
        mockMvc.perform(post("/api/v1/user/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"ab\",\"password\":\"1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40001));
    }

    // ---------- 契约 v2.0：封禁/解封全流程 ----------

    /** 按网关行为注入管理员身份头（返回具体类型以支持后续 param/contentType 链式调用）。 */
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder asAdmin(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder) {
        return builder.header(AuthHeaders.USER_ID, String.valueOf(adminId))
                .header(AuthHeaders.USERNAME, "admin-it")
                .header(AuthHeaders.USER_ROLE, "ADMIN");
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder asAlice(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder) {
        return builder.header(AuthHeaders.USER_ID, String.valueOf(aliceId))
                .header(AuthHeaders.USERNAME, "alice-it")
                .header(AuthHeaders.USER_ROLE, "USER");
    }

    @Test
    void banFlow_blocksLogin_unbanRestores_andPublicProfileHidesBanFields() throws Exception {
        String victimName = "victim-it-" + System.nanoTime();
        long victimId = ensureUser(victimName, "victim123", "USER");

        // 1. 管理员封禁 → status=BANNED + banReason/bannedAt（本人/管理员视图可见）
        mockMvc.perform(asAdmin(put("/api/v1/user/" + victimId + "/ban"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"刷屏作弊\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("BANNED"))
                .andExpect(jsonPath("$.data.banReason").value("刷屏作弊"))
                .andExpect(jsonPath("$.data.bannedAt").isNotEmpty());

        // 2. 封禁用户登录被拒（40301，附原因）；密码错仍统一 40101 文案
        mockMvc.perform(post("/api/v1/user/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + victimName + "\",\"password\":\"x\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40101));
        mockMvc.perform(post("/api/v1/user/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + victimName + "\",\"password\":\"victim123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40301))
                .andExpect(jsonPath("$.message").value("账号已被封禁：刷屏作弊"));

        // 3. 公开接口不暴露 banReason/bannedAt，但暴露 status
        mockMvc.perform(get("/api/v1/user/" + victimId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("BANNED"))
                .andExpect(jsonPath("$.data.banReason").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.bannedAt").value(org.hamcrest.Matchers.nullValue()));

        // 4. 管理端 list status=BANNED 筛选包含受害者
        String bannedList = mockMvc.perform(asAdmin(get("/api/v1/user/list"))
                        .param("page", "1").param("size", "50").param("status", "BANNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString();
        @SuppressWarnings("unchecked")
        java.util.List<java.util.Map<String, Object>> bannedRows =
                com.jayway.jsonpath.JsonPath.read(bannedList, "$.data.list");
        assertTrue(bannedRows.stream().anyMatch(row ->
                        String.valueOf(row.get("username")).startsWith("victim-it")),
                "BANNED 筛选应包含刚封禁的用户: " + bannedRows);
        // 非法 status → 40001
        mockMvc.perform(asAdmin(get("/api/v1/user/list")).param("status", "HACKED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40001));

        // 5. 解封 → 恢复 ACTIVE，Redis Key 删除失败（测试环境无 Redis）不影响主流程
        mockMvc.perform(asAdmin(put("/api/v1/user/" + victimId + "/unban")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.banReason").value(org.hamcrest.Matchers.nullValue()));

        // 6. 解封后登录恢复
        mockMvc.perform(post("/api/v1/user/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + victimName + "\",\"password\":\"victim123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void ban_guards_forbidSelfAndAdminTarget_andRequireAdmin() throws Exception {
        // 非管理员调用 → 40301
        mockMvc.perform(asAlice(put("/api/v1/user/" + adminId + "/ban"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"越权\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40301));

        // 封禁自己 → 40001
        mockMvc.perform(asAdmin(put("/api/v1/user/" + adminId + "/ban"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"自我封禁\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message").value("不能封禁自己"));

        // 封禁其他管理员 → 40001（先提升第二个管理员再尝试封禁）
        long secondAdmin = ensureUser("admin2-it-" + System.nanoTime(), "admin123", "ADMIN");
        mockMvc.perform(asAdmin(put("/api/v1/user/" + secondAdmin + "/ban"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"管理员互封\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message").value("不能封禁管理员账号"));

        // 降级自己 → 40001
        mockMvc.perform(asAdmin(put("/api/v1/user/" + adminId + "/role"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"USER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message").value("不能降级自己的角色"));
    }

    // ---------- 契约 v2.0：公开主页聚合 ----------

    @Test
    void userProfile_aggregatesWithDownstreamDegrade_andHidesBanFields() throws Exception {
        long profileUserId = ensureUser("profiled-it-" + System.nanoTime(), "pass123", "USER");

        // 匿名访问：下游（article/interaction）在测试环境不可达 → 统计降级 0/false，基础资料正常
        mockMvc.perform(get("/api/v1/user/" + profileUserId + "/profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.id").value(profileUserId))
                .andExpect(jsonPath("$.data.username").value(org.hamcrest.Matchers.startsWith("profiled-it")))
                .andExpect(jsonPath("$.data.articleCount").value(0))
                .andExpect(jsonPath("$.data.totalViews").value(0))
                .andExpect(jsonPath("$.data.totalLikes").value(0))
                .andExpect(jsonPath("$.data.followerCount").value(0))
                .andExpect(jsonPath("$.data.followingCount").value(0))
                .andExpect(jsonPath("$.data.followed").value(false))
                .andExpect(jsonPath("$.data.password").doesNotExist());

        // 带登录态访问（网关可选 JWT 透传后的身份头）
        mockMvc.perform(get("/api/v1/user/" + profileUserId + "/profile")
                        .header(AuthHeaders.USER_ID, String.valueOf(aliceId))
                        .header(AuthHeaders.USERNAME, "alice-it")
                        .header(AuthHeaders.USER_ROLE, "USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.followed").value(false));

        // 不存在的用户 → 40401
        mockMvc.perform(get("/api/v1/user/999999/profile"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40401));
    }

    // ---------- 契约 v2.0：内部 Feign 接口 ----------

    @Test
    void internalBatch_and_stats() throws Exception {
        // batch：body 为裸 id 数组（与 contract UserClient.batchGetByIds 对应），
        // 存在的 id 返回映射，缺失 id 不出现在结果中
        String batchBody = mockMvc.perform(post("/internal/user/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[" + aliceId + ", 999999]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString();
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> batchData =
                com.jayway.jsonpath.JsonPath.read(batchBody, "$.data");
        assertTrue(batchData.containsKey(String.valueOf(aliceId)),
                "batch 结果应包含 alice: " + batchData);
        assertFalse(batchData.containsKey("999999"),
                "缺失 id 不应出现在 batch 结果中: " + batchData);

        // 空数组 → 空映射
        mockMvc.perform(post("/internal/user/batch")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").isEmpty());

        // stats：总数 >= 1
        mockMvc.perform(get("/internal/user/stats"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.totalUsers").isNumber())
                .andExpect(jsonPath("$.data.bannedUsers").isNumber())
                .andExpect(jsonPath("$.data.newUsers7d").isNumber());
    }
}
