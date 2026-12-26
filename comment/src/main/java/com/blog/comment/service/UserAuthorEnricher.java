package com.blog.comment.service;

import com.blog.common.core.Result;
import com.blog.contract.dto.CommentNodeDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.feign.UserClient;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 评论作者信息补全（契约 v2.0）：节点作者 userId 与被回复人 replyToUserId 去重后，
 * 优先一次 UserClient.batchGetByIds 批量查询，未命中的降级单查 UserClient.getById。
 * 本地 ConcurrentHashMap + 过期时间戳做 5 分钟缓存（不引入新依赖）。
 * Feign 失败/查不到时 username、nickname、avatarUrl、replyToNickname 置 null 降级，
 * 绝不向上抛错导致接口 500；失败结果不缓存。
 */
@Component
public class UserAuthorEnricher {

    static final long DEFAULT_TTL_MILLIS = TimeUnit.MINUTES.toMillis(5);

    private final UserClient userClient;
    private final ConcurrentHashMap<Long, CachedUser> cache = new ConcurrentHashMap<>();

    /** 包内可见，单测可调短以验证过期刷新。 */
    volatile long ttlMillis = DEFAULT_TTL_MILLIS;

    public UserAuthorEnricher(UserClient userClient) {
        this.userClient = userClient;
    }

    private record CachedUser(UserInfoDTO user, long expireAt) {
    }

    /** 就地补全节点集合的 username/nickname/avatarUrl 与 replyToNickname。 */
    public void enrich(Collection<CommentNodeDTO> nodes) {
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        Set<Long> userIds = new HashSet<>();
        for (CommentNodeDTO node : nodes) {
            if (node.getUserId() != null) {
                userIds.add(node.getUserId());
            }
            if (node.getReplyToUserId() != null) {
                userIds.add(node.getReplyToUserId());
            }
        }
        Map<Long, UserInfoDTO> resolved = resolveAll(userIds);
        for (CommentNodeDTO node : nodes) {
            UserInfoDTO user = node.getUserId() == null ? null : resolved.get(node.getUserId());
            if (user != null) {
                node.setUsername(displayName(user));
                node.setNickname(displayNickname(user));
                node.setAvatarUrl(user.getAvatarUrl());
            }
            // user == null：Feign 失败或用户不存在 → 降级为 null，节点原样返回
            UserInfoDTO replyTo = node.getReplyToUserId() == null ? null : resolved.get(node.getReplyToUserId());
            if (replyTo != null) {
                node.setReplyToNickname(displayNickname(replyTo));
            }
        }
    }

    /** 单个 userId 的展示名（approve 事件等场景）；失败返回 null。 */
    public String displayNameOf(Long userId) {
        if (userId == null) {
            return null;
        }
        UserInfoDTO user = resolve(userId);
        return user == null ? null : displayName(user);
    }

    private String displayName(UserInfoDTO user) {
        return user.getUsername() != null ? user.getUsername() : user.getNickname();
    }

    /** 展示昵称（CSDN 风格昵称优先），无昵称回退用户名。 */
    private String displayNickname(UserInfoDTO user) {
        return user.getNickname() != null && !user.getNickname().isBlank()
                ? user.getNickname() : user.getUsername();
    }

    private UserInfoDTO resolve(Long userId) {
        long now = System.currentTimeMillis();
        CachedUser cached = cache.get(userId);
        if (cached != null && now < cached.expireAt()) {
            return cached.user();
        }
        UserInfoDTO user = fetchUser(userId);
        if (user != null) {
            cache.put(userId, new CachedUser(user, now + ttlMillis));
        }
        return user;
    }

    /** 批量解析：未缓存/已过期的 id 先走 batchGetByIds，未命中的逐个降级单查，全部结果写缓存。 */
    private Map<Long, UserInfoDTO> resolveAll(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        long now = System.currentTimeMillis();
        List<Long> missing = ids.stream().filter(id -> {
            CachedUser cached = cache.get(id);
            return cached == null || now >= cached.expireAt();
        }).toList();
        Map<Long, UserInfoDTO> result = new HashMap<>(ids.size() * 2);
        if (!missing.isEmpty()) {
            Map<Long, UserInfoDTO> batch = fetchBatch(missing);
            for (Long id : missing) {
                UserInfoDTO user = batch == null ? null : batch.get(id);
                if (user == null) {
                    // 批量结果未包含（或批量失败）：降级单查
                    user = fetchUser(id);
                }
                if (user != null) {
                    cache.put(id, new CachedUser(user, now + ttlMillis));
                    result.put(id, user); // 刚查到的直接用，不回读缓存（避免 TTL=0 退化场景）
                }
            }
        }
        for (Long id : ids) {
            if (result.containsKey(id)) {
                continue;
            }
            CachedUser cached = cache.get(id);
            if (cached != null && now < cached.expireAt()) {
                result.put(id, cached.user());
            }
        }
        return result;
    }

    /** 批量查询：Feign 异常或非 OK 一律返回 null，触发逐个降级单查。 */
    private Map<Long, UserInfoDTO> fetchBatch(List<Long> ids) {
        try {
            Result<Map<Long, UserInfoDTO>> resp = userClient.batchGetByIds(ids);
            if (resp == null || resp.getCode() != Result.OK || resp.getData() == null) {
                return null;
            }
            return resp.getData();
        } catch (Exception e) {
            return null;
        }
    }

    private UserInfoDTO fetchUser(Long userId) {
        try {
            Result<UserInfoDTO> resp = userClient.getById(userId);
            if (resp == null || resp.getCode() != Result.OK || resp.getData() == null) {
                return null;
            }
            return resp.getData();
        } catch (Exception e) {
            // user-service 不可用：降级，不缓存失败结果
            return null;
        }
    }
}
