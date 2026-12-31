package com.blog.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.blog.common.core.AuthCacheKeys;
import com.blog.common.core.BizException;
import com.blog.common.core.ErrorCode;
import com.blog.common.core.JwtUtil;
import com.blog.common.core.PageResult;
import com.blog.common.core.Roles;
import com.blog.contract.dto.AuthorStatsDTO;
import com.blog.contract.dto.UserAuthStateDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.dto.UserStatsDTO;
import com.blog.contract.feign.ArticleInternalClient;
import com.blog.contract.feign.InteractionInternalClient;
import com.blog.user.dto.AuthResponse;
import com.blog.user.dto.LoginRequest;
import com.blog.user.dto.RegisterRequest;
import com.blog.user.dto.UpdateMeRequest;
import com.blog.user.dto.UserProfileDTO;
import com.blog.user.entity.User;
import com.blog.user.mapper.UserMapper;
import com.blog.user.service.UserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 用户服务实现（契约 v2.0 安全强化版）。
 * <ul>
 *   <li>数据库持久化 {@code status} 与 {@code token_version} 作为唯一权威源；</li>
 *   <li>封禁、解封、改角色均使用原子局部更新并强同步 Redis {@code user:auth:{uid}}，失败回滚事务；</li>
 *   <li>提供 {@code /internal/user/{id}/auth-state} 供网关在 Redis 缓存缺失或重建时回源核验并回填。</li>
 * </ul>
 */
@Slf4j
@Service
public class UserServiceImpl implements UserService {

    /** 登录失败限流：同一用户名 15 分钟内最多 5 次。 */
    static final int LOGIN_FAIL_LIMIT = 5;
    static final Duration LOGIN_FAIL_WINDOW = Duration.ofMinutes(15);
    static final String LOGIN_FAIL_KEY_PREFIX = "login:fail:";

    /** 统一实时鉴权态与兼容封禁态 Redis Key 前缀（统一引用 common-core 常量）。 */
    public static final String AUTH_STATE_KEY_PREFIX = AuthCacheKeys.USER_AUTH_STATE_PREFIX;
    public static final String BANNED_KEY_PREFIX = AuthCacheKeys.USER_BANNED_PREFIX;
    public static final String TOKEN_MIN_IAT_PREFIX = AuthCacheKeys.USER_TOKEN_MIN_IAT_PREFIX;

    /** reason 缺省文案（封禁时未填原因写入库与 Redis）。 */
    static final String DEFAULT_BAN_REASON = "违反社区规范";
    /** 批量查询单次上限，防止内部接口被超大入参打爆。 */
    static final int BATCH_MAX_IDS = 1000;

    static final String MSG_BAD_CREDENTIALS = "用户名或密码错误";
    static final String MSG_USERNAME_TAKEN = "用户名已存在";
    static final String MSG_USER_NOT_FOUND = "用户不存在";

    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder;
    private final StringRedisTemplate redisTemplate;
    private final ArticleInternalClient articleInternalClient;
    private final InteractionInternalClient interactionInternalClient;
    private final String jwtSecret;
    private final long jwtTtlMinutes;
    /** Redis 不可用时的进程内登录失败限流兜底。 */
    private final ConcurrentHashMap<String, LocalFailBucket> localLoginFails = new ConcurrentHashMap<>();

    public UserServiceImpl(UserMapper userMapper,
                           PasswordEncoder passwordEncoder,
                           StringRedisTemplate redisTemplate,
                           ArticleInternalClient articleInternalClient,
                           InteractionInternalClient interactionInternalClient,
                           @Value("${blog.jwt.secret}") String jwtSecret,
                           @Value("${blog.jwt.ttl-minutes}") long jwtTtlMinutes) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
        this.redisTemplate = redisTemplate;
        this.articleInternalClient = articleInternalClient;
        this.interactionInternalClient = interactionInternalClient;
        JwtUtil.requireValidSecret(jwtSecret);
        this.jwtSecret = jwtSecret;
        this.jwtTtlMinutes = jwtTtlMinutes;
    }

    // ---------- 公开接口 ----------

    @Override
    public AuthResponse register(RegisterRequest req) {
        String username = req.getUsername().trim();
        Long count = userMapper.selectCount(
                new LambdaQueryWrapper<User>().eq(User::getUsername, username));
        if (count != null && count > 0) {
            throw new BizException(ErrorCode.CONFLICT, MSG_USERNAME_TAKEN);
        }
        User user = new User();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(req.getPassword()));
        user.setNickname(StringUtils.hasText(req.getNickname()) ? req.getNickname().trim() : username);
        user.setRole(Roles.USER);
        user.setStatus(User.STATUS_ACTIVE);
        user.setTokenVersion(1);
        user.setDeleted(0);
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException e) {
            // uk_username 对已逻辑删除的用户同样生效，并发/残留场景兜底
            throw new BizException(ErrorCode.CONFLICT, MSG_USERNAME_TAKEN);
        }
        cacheAuthStateBestEffort(user.getId(), User.STATUS_ACTIVE, user.getRole(), 1, null);
        return new AuthResponse(signToken(user.getId(), user.getUsername(), user.getRole(), 1), toDTO(user));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changeAdminPassword(long uid, String currentPassword, String newPassword) {
        if (newPassword.codePointCount(0, newPassword.length()) < 8 ||
                newPassword.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new BizException(ErrorCode.BAD_REQUEST, "新密码需至少 8 位，且不能超过 72 字节");
        }
        User user = requireUser(uid);
        if (!Roles.ADMIN.equals(user.getRole()) || !User.STATUS_ACTIVE.equals(user.getStatus())) {
            throw new BizException(ErrorCode.FORBIDDEN, "需要有效的管理员身份");
        }
        checkLoginFailLimit(user.getUsername());
        if (!passwordEncoder.matches(currentPassword, user.getPassword())) {
            recordLoginFail(user.getUsername());
            throw new BizException(ErrorCode.BAD_REQUEST, "当前密码不正确");
        }
        if (passwordEncoder.matches(newPassword, user.getPassword())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请使用不同的新密码");
        }
        // P1-1：匹配条件用库内真实 token_version（兼容存量历史 0 值行），新值归一到 >=1 后递增
        int dbVersion = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        int nextVersion = tokenVersionOf(user) + 1;
        int changed = userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, uid).eq(User::getRole, Roles.ADMIN)
                .eq(User::getStatus, User.STATUS_ACTIVE).eq(User::getTokenVersion, dbVersion)
                .set(User::getPassword, passwordEncoder.encode(newPassword))
                .set(User::getTokenVersion, nextVersion));
        if (changed != 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "账号状态已变化，请重新登录");
        }
        writeAuthStateStrict(uid, User.STATUS_ACTIVE, Roles.ADMIN, nextVersion, null);
        writeTokenMinIatStrict(uid, System.currentTimeMillis());
        clearLoginFail(user.getUsername());
    }

    @Override
    public AuthResponse login(LoginRequest req) {
        String username = req.getUsername().trim();
        checkLoginFailLimit(username);
        User user = userMapper.selectOne(
                new LambdaQueryWrapper<User>().eq(User::getUsername, username));
        if (user == null || !passwordEncoder.matches(req.getPassword(), user.getPassword())) {
            recordLoginFail(username);
            throw new BizException(ErrorCode.UNAUTHORIZED, MSG_BAD_CREDENTIALS);
        }
        // 契约 v2.0 §2.1.3：封禁用户在 user-service 直接查库校验 status，拒绝签发 JWT
        if (User.STATUS_BANNED.equals(user.getStatus())) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "账号已被封禁：" + banReasonOf(user));
        }
        clearLoginFail(username);
        int tv = tokenVersionOf(user);
        cacheAuthStateBestEffort(user.getId(), statusOf(user), user.getRole(), tv, user.getBanReason());
        return new AuthResponse(signToken(user.getId(), user.getUsername(), user.getRole(), tv), toDTO(user));
    }

    @Override
    public UserInfoDTO me(long uid) {
        User user = userMapper.selectById(uid);
        if (user == null) {
            throw notFound();
        }
        return toDTO(user);
    }

    @Override
    public UserInfoDTO updateMe(long uid, UpdateMeRequest req) {
        User user = userMapper.selectById(uid);
        if (user == null) {
            throw notFound();
        }
        // SEC-07：仅局部更新资料字段，避免完整实体 updateById 并发覆盖 role/status/token_version
        LambdaUpdateWrapper<User> update = new LambdaUpdateWrapper<User>().eq(User::getId, uid);
        boolean dirty = false;
        if (StringUtils.hasText(req.getNickname())) {
            String nick = req.getNickname().trim();
            update.set(User::getNickname, nick);
            user.setNickname(nick);
            dirty = true;
        }
        if (req.getAvatarUrl() != null) {
            String avatar = req.getAvatarUrl().trim();
            update.set(User::getAvatarUrl, avatar);
            user.setAvatarUrl(avatar);
            dirty = true;
        }
        if (req.getBio() != null) {
            String bio = req.getBio().trim();
            update.set(User::getBio, bio);
            user.setBio(bio);
            dirty = true;
        }
        if (dirty) {
            userMapper.update(null, update);
        }
        return toDTO(user);
    }

    @Override
    public UserInfoDTO getPublicProfile(long id) {
        return toPublicDTO(requireUser(id));
    }

    @Override
    public UserProfileDTO getUserProfile(long id, Long viewerId) {
        User user = requireUser(id);
        AuthorStatsDTO articleStats = degrade(
                () -> articleInternalClient.authorStats(id).getData(),
                "文章统计", id);
        AuthorStatsDTO followStats = degrade(
                () -> {
                    Map<Long, AuthorStatsDTO> data =
                            interactionInternalClient.batchAuthorStats(viewerId, List.of(id)).getData();
                    return data == null ? null : data.get(id);
                },
                "互动统计", id);
        return new UserProfileDTO(
                user.getId(),
                user.getUsername(),
                user.getNickname(),
                user.getAvatarUrl(),
                user.getBio(),
                user.getRole(),
                user.getCreatedAt(),
                longOrZero(articleStats == null ? null : articleStats.getArticleCount()),
                longOrZero(articleStats == null ? null : articleStats.getTotalViews()),
                longOrZero(articleStats == null ? null : articleStats.getTotalLikes()),
                longOrZero(articleStats == null ? null : articleStats.getTotalFavorites()),
                longOrZero(articleStats == null ? null : articleStats.getTotalComments()),
                longOrZero(followStats == null ? null : followStats.getFollowerCount()),
                longOrZero(followStats == null ? null : followStats.getFollowingCount()),
                followStats != null && Boolean.TRUE.equals(followStats.getFollowed()));
    }

    // ---------- 管理端 ----------

    @Override
    public PageResult<UserInfoDTO> adminList(int page, int size, String keyword, String status) {
        long pageNum = Math.max(page, 1);
        long pageSize = size <= 0 ? 10 : Math.min(size, 100);
        if (StringUtils.hasText(status) && !User.STATUS_ACTIVE.equals(status) && !User.STATUS_BANNED.equals(status)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "status 仅支持 ACTIVE/BANNED");
        }
        LambdaQueryWrapper<User> countWrapper = new LambdaQueryWrapper<>();
        LambdaQueryWrapper<User> listWrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            countWrapper.and(w -> w.like(User::getUsername, kw).or().like(User::getNickname, kw));
            listWrapper.and(w -> w.like(User::getUsername, kw).or().like(User::getNickname, kw));
        }
        if (StringUtils.hasText(status)) {
            countWrapper.eq(User::getStatus, status);
            listWrapper.eq(User::getStatus, status);
        }
        Long total = userMapper.selectCount(countWrapper);
        long offset = (pageNum - 1) * pageSize;
        listWrapper.orderByDesc(User::getId).last("LIMIT " + offset + ", " + pageSize);
        List<User> records = userMapper.selectList(listWrapper);
        return PageResult.of(total == null ? 0 : total, records.stream().map(this::toDTO).toList());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserInfoDTO updateRole(long id, String role, long operatorId) {
        if (!Roles.USER.equals(role) && !Roles.ADMIN.equals(role)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "role 仅支持 USER/ADMIN");
        }
        if (id == operatorId && !Roles.ADMIN.equals(role)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不能降级自己的角色");
        }
        // P1-3：事务内 FOR UPDATE 锁行读取权威记录，与 ban/unban 串行化，消除并发状态分裂
        User user = userMapper.selectByIdForUpdate(id);
        if (user == null) {
            throw notFound();
        }
        // P1-3：封禁用户禁止提权为 ADMIN（业务预检）
        if (Roles.ADMIN.equals(role) && !User.STATUS_ACTIVE.equals(statusOf(user))) {
            throw new BizException(ErrorCode.BAD_REQUEST, "封禁用户不能提升为管理员");
        }
        // R2-SEC-B02：事务内加行锁核查在任管理员列表，防止并发互降导致无管理员
        if (Roles.ADMIN.equals(user.getRole()) && Roles.USER.equals(role)) {
            List<Long> adminIds = userMapper.selectAdminIdsForUpdate();
            if (adminIds != null && adminIds.size() <= 1) {
                throw new BizException(ErrorCode.BAD_REQUEST, "不能降级最后一个管理员");
            }
        }
        boolean roleChanged = !Objects.equals(user.getRole(), role);
        int currentTv = tokenVersionOf(user);
        int nextTv = roleChanged ? currentTv + 1 : currentTv;

        if (roleChanged) {
            // R2-SEC-B02 / SEC-07 / P1-3：原子局部更新 role 与 token_version（行锁内读改写），
            // 不覆盖 ban_reason；提升为 ADMIN 时附加 ACTIVE 条件兜底防提权封禁用户
            LambdaUpdateWrapper<User> update = new LambdaUpdateWrapper<User>()
                    .eq(User::getId, id)
                    .set(User::getRole, role)
                    .set(User::getTokenVersion, nextTv);
            if (Roles.ADMIN.equals(role)) {
                update.eq(User::getStatus, User.STATUS_ACTIVE);
            }
            int changed = userMapper.update(null, update);
            if (changed != 1) {
                throw new BizException(ErrorCode.BAD_REQUEST, "账号状态已变化，请刷新后重试");
            }
            user.setRole(role);
            user.setTokenVersion(nextTv);
            // 同步权威鉴权态与兼容 min-iat，失败抛 50001 回滚事务
            writeAuthStateStrict(id, statusOf(user), role, nextTv, user.getBanReason());
            writeTokenMinIatStrict(id, System.currentTimeMillis());
        }
        log.info("审计事件=USER_ROLE_UPDATED targetUserId={} operatorId={} role={} tv={}", id, operatorId, role, nextTv);
        return toDTO(user);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserInfoDTO ban(long id, String reason, long operatorId) {
        if (id == operatorId) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不能封禁自己");
        }
        // P1-3：事务内 FOR UPDATE 锁行读取权威记录，与 updateRole/unban 串行化，消除并发状态分裂
        User user = userMapper.selectByIdForUpdate(id);
        if (user == null) {
            throw notFound();
        }
        if (Roles.ADMIN.equals(user.getRole())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不能封禁管理员账号");
        }
        // B1 幂等保障：已封禁用户重试封禁时幂等同步缓存并返回，避免举报重试报假错
        if (User.STATUS_BANNED.equals(user.getStatus())) {
            int tv = tokenVersionOf(user);
            writeAuthStateStrict(id, User.STATUS_BANNED, user.getRole(), tv, banReasonOf(user));
            writeBanCacheStrict(id, banReasonOf(user));
            return toDTO(user);
        }

        String finalReason = StringUtils.hasText(reason) ? reason.trim() : DEFAULT_BAN_REASON;
        LocalDateTime now = LocalDateTime.now();
        int nextTv = tokenVersionOf(user) + 1;
        // R2-SEC-B02 / SEC-07 / P1-3：原子局部更新且带 role <> ADMIN 条件，防止并发提权后仍被封禁；
        // 行锁内直接写入计算后的 nextTv（兼容存量 <1 历史值归一），保证 DB 与 Redis 版本一致
        int updated = userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, id)
                .ne(User::getRole, Roles.ADMIN)
                .set(User::getStatus, User.STATUS_BANNED)
                .set(User::getBanReason, finalReason)
                .set(User::getBannedAt, now)
                .set(User::getTokenVersion, nextTv));
        if (updated == 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不能封禁管理员账号");
        }
        user.setStatus(User.STATUS_BANNED);
        user.setBanReason(finalReason);
        user.setBannedAt(now);
        user.setTokenVersion(nextTv);

        writeAuthStateStrict(id, User.STATUS_BANNED, user.getRole(), nextTv, finalReason);
        writeBanCacheStrict(id, finalReason);
        // SEC-08：审计日志不记录明文原因
        log.info("审计事件=USER_BANNED targetUserId={} operatorId={} tv={}", id, operatorId, nextTv);
        return toDTO(user);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public UserInfoDTO unban(long id) {
        // P1-3：事务内 FOR UPDATE 锁行读取权威记录，与 updateRole/ban 串行化，消除并发状态分裂
        User user = userMapper.selectByIdForUpdate(id);
        if (user == null) {
            throw notFound();
        }
        int tv = tokenVersionOf(user);
        // SEC-07：原子局部更新解封字段，不覆盖并发修改的 role/token_version
        userMapper.update(null, new LambdaUpdateWrapper<User>()
                .eq(User::getId, id)
                .set(User::getStatus, User.STATUS_ACTIVE)
                .set(User::getBanReason, null)
                .set(User::getBannedAt, null));
        user.setStatus(User.STATUS_ACTIVE);
        user.setBanReason(null);
        user.setBannedAt(null);

        writeAuthStateStrict(id, User.STATUS_ACTIVE, user.getRole(), tv, null);
        try {
            redisTemplate.delete(BANNED_KEY_PREFIX + id);
        } catch (Exception e) {
            log.error("删除 Redis 封禁态失败 id={}: {}", id, e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "解封状态同步失败，请稍后重试");
        }
        log.info("审计事件=USER_UNBANNED targetUserId={}", id);
        return toDTO(user);
    }

    // ---------- 内部 Feign ----------

    @Override
    public UserInfoDTO internalGetById(long id) {
        return toDTO(requireUser(id));
    }

    @Override
    public Map<Long, UserInfoDTO> internalBatch(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<Long> distinctIds = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (distinctIds.isEmpty()) {
            return Map.of();
        }
        if (distinctIds.size() > BATCH_MAX_IDS) {
            throw new BizException(ErrorCode.BAD_REQUEST, "单次批量查询不能超过 " + BATCH_MAX_IDS + " 个用户");
        }
        return userMapper.selectBatchIds(distinctIds).stream()
                .collect(java.util.stream.Collectors.toMap(User::getId, this::toDTO));
    }

    @Override
    public List<Long> internalAllUserIds() {
        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<User>()
                .select(User::getId)
                .eq(User::getRole, Roles.USER)
                .orderByAsc(User::getId);
        return userMapper.selectList(wrapper).stream().map(User::getId).toList();
    }

    @Override
    public UserStatsDTO internalStats() {
        Long totalUsers = userMapper.selectCount(new LambdaQueryWrapper<User>());
        Long bannedUsers = userMapper.selectCount(
                new LambdaQueryWrapper<User>().eq(User::getStatus, User.STATUS_BANNED));
        Long newUsers7d = userMapper.selectCount(
                new LambdaQueryWrapper<User>().ge(User::getCreatedAt, LocalDateTime.now().minusDays(7)));
        return new UserStatsDTO(
                totalUsers == null ? 0 : totalUsers,
                bannedUsers == null ? 0 : bannedUsers,
                newUsers7d == null ? 0 : newUsers7d);
    }

    @Override
    public UserAuthStateDTO internalAuthState(long id) {
        User user = requireUser(id);
        String status = statusOf(user);
        int tv = tokenVersionOf(user);
        String banReason = User.STATUS_BANNED.equals(status) ? banReasonOf(user) : null;
        // 顺手尽力回填 Redis 缓存，加速后续请求
        cacheAuthStateBestEffort(id, status, user.getRole(), tv, banReason);
        return new UserAuthStateDTO(user.getId(), status, user.getRole(), tv, banReason);
    }

    // ---------- 内部方法 ----------

    private String signToken(long uid, String username, String role, int tokenVersion) {
        return JwtUtil.sign(uid, username, role, tokenVersion, jwtSecret, jwtTtlMinutes);
    }

    private User requireUser(long id) {
        User user = userMapper.selectById(id);
        if (user == null) {
            throw notFound();
        }
        return user;
    }

    private BizException notFound() {
        return new BizException(ErrorCode.NOT_FOUND, MSG_USER_NOT_FOUND);
    }

    private static int tokenVersionOf(User user) {
        return user.getTokenVersion() == null || user.getTokenVersion() < 1 ? 1 : user.getTokenVersion();
    }

    private static String statusOf(User user) {
        return StringUtils.hasText(user.getStatus()) ? user.getStatus() : User.STATUS_ACTIVE;
    }

    private String banReasonOf(User user) {
        return StringUtils.hasText(user.getBanReason()) ? user.getBanReason() : DEFAULT_BAN_REASON;
    }

    /** 统一实时鉴权态写 Redis（写失败抛 50001 回滚事务）。 */
    private void writeAuthStateStrict(long uid, String status, String role, int tokenVersion, String banReason) {
        try {
            String encoded = AuthCacheKeys.encodeAuthState(status, role, tokenVersion, banReason);
            redisTemplate.opsForValue().set(AUTH_STATE_KEY_PREFIX + uid, encoded);
        } catch (Exception e) {
            log.error("写入 Redis 统一鉴权态失败 uid={}: {}", uid, e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "权限状态同步失败，请稍后重试");
        }
    }

    /** 登录/注册/回源查库后尽力回填 Redis，不阻断主流程（网关未命中仍会回源 DB）。 */
    private void cacheAuthStateBestEffort(long uid, String status, String role, int tokenVersion, String banReason) {
        try {
            String encoded = AuthCacheKeys.encodeAuthState(status, role, tokenVersion, banReason);
            redisTemplate.opsForValue().setIfAbsent(AUTH_STATE_KEY_PREFIX + uid, encoded);
        } catch (Exception e) {
            log.warn("回填 Redis 统一鉴权态失败（网关将按需回源）uid={}: {}", uid, e.getMessage());
        }
    }

    /** 兼容封禁态写 Redis（写失败抛 50001 回滚事务）。 */
    private void writeBanCacheStrict(long uid, String reason) {
        try {
            redisTemplate.opsForValue().set(BANNED_KEY_PREFIX + uid, banReasonValue(reason));
        } catch (Exception e) {
            log.error("写入 Redis 封禁态失败 uid={}: {}", uid, e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "封禁状态同步失败，请稍后重试");
        }
    }

    /** 兼容 min-iat 写 Redis（写失败抛 50001 回滚事务）。 */
    private void writeTokenMinIatStrict(long uid, long minIatMs) {
        try {
            Duration ttl = Duration.ofMinutes(Math.max(jwtTtlMinutes, 60L));
            redisTemplate.opsForValue().set(TOKEN_MIN_IAT_PREFIX + uid, String.valueOf(minIatMs), ttl);
        } catch (Exception e) {
            log.error("写入 Redis 角色变更失效时间失败 uid={}: {}", uid, e.getMessage());
            throw new BizException(ErrorCode.SERVER_ERROR, "权限状态同步失败，请稍后重试");
        }
    }

    static String banReasonValue(String reason) {
        return StringUtils.hasText(reason) ? reason : DEFAULT_BAN_REASON;
    }

    private long longOrZero(Long value) {
        return value == null ? 0L : value;
    }

    private <T> T degrade(Supplier<T> call, String label, long userId) {
        try {
            T data = call.get();
            if (data == null) {
                log.warn("{}返回为空，降级为默认值 userId={}", label, userId);
            }
            return data;
        } catch (Exception e) {
            log.warn("{}调用失败，降级为默认值 userId={}: {}", label, userId, e.getMessage());
            return null;
        }
    }

    private void checkLoginFailLimit(String username) {
        try {
            String count = redisTemplate.opsForValue().get(LOGIN_FAIL_KEY_PREFIX + username);
            if (count != null && Long.parseLong(count) >= LOGIN_FAIL_LIMIT) {
                throw new BizException(
                        ErrorCode.UNAUTHORIZED, "登录失败次数过多，请15分钟后再试");
            }
            return;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Redis 不可用，切换进程内登录失败限流兜底: {}", e.getMessage());
        }
        LocalFailBucket bucket = localLoginFails.get(username);
        if (bucket != null && System.currentTimeMillis() < bucket.expiresAtMs && bucket.count >= LOGIN_FAIL_LIMIT) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "登录失败次数过多，请15分钟后再试");
        }
    }

    private void recordLoginFail(String username) {
        try {
            String key = LOGIN_FAIL_KEY_PREFIX + username;
            Long count = redisTemplate.opsForValue().increment(key);
            if (count != null) {
                // 每次检查 TTL 缺失即补设，消除 INCR 成功但首次 expire 失败导致永久锁定的风险
                Long ttl = redisTemplate.getExpire(key);
                if (count == 1L || ttl == null || ttl < 0) {
                    redisTemplate.expire(key, LOGIN_FAIL_WINDOW);
                }
            }
            return;
        } catch (Exception e) {
            log.warn("Redis 不可用，记录进程内登录失败计数兜底: {}", e.getMessage());
        }
        long now = System.currentTimeMillis();
        localLoginFails.compute(username, (k, existing) -> {
            if (existing == null || now >= existing.expiresAtMs) {
                return new LocalFailBucket(1, now + LOGIN_FAIL_WINDOW.toMillis());
            }
            return new LocalFailBucket(existing.count + 1, existing.expiresAtMs);
        });
    }

    private void clearLoginFail(String username) {
        localLoginFails.remove(username);
        try {
            redisTemplate.delete(LOGIN_FAIL_KEY_PREFIX + username);
        } catch (Exception e) {
            log.warn("Redis 不可用，跳过登录失败计数清理: {}", e.getMessage());
        }
    }

    private record LocalFailBucket(int count, long expiresAtMs) {}

    /** 实体 → 契约 DTO（完整视图：本人/内部/管理端），绝不携带密码。 */
    private UserInfoDTO toDTO(User user) {
        UserInfoDTO dto = new UserInfoDTO();
        dto.setId(user.getId());
        dto.setUsername(user.getUsername());
        dto.setNickname(user.getNickname());
        dto.setAvatarUrl(user.getAvatarUrl());
        dto.setBio(user.getBio());
        dto.setRole(user.getRole());
        dto.setStatus(statusOf(user));
        dto.setBanReason(user.getBanReason());
        dto.setBannedAt(user.getBannedAt());
        dto.setCreatedAt(user.getCreatedAt());
        return dto;
    }

    /** 公开视图：契约 v2.0 §1.1 公开接口不返回 banReason/bannedAt。 */
    private UserInfoDTO toPublicDTO(User user) {
        UserInfoDTO dto = toDTO(user);
        dto.setBanReason(null);
        dto.setBannedAt(null);
        return dto;
    }
}
