package com.blog.comment.service;

import com.blog.common.core.Result;
import com.blog.contract.dto.CommentNodeDTO;
import com.blog.contract.dto.UserInfoDTO;
import com.blog.contract.feign.UserClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 作者信息补全（5 分钟本地缓存 + Feign 失败降级）的纯 Mockito 单测。 */
@ExtendWith(MockitoExtension.class)
class UserAuthorEnricherTest {

    @Mock
    private UserClient userClient;

    private UserAuthorEnricher enricher;

    @BeforeEach
    void setUp() {
        enricher = new UserAuthorEnricher(userClient);
    }

    private static UserInfoDTO user(long id, String username, String nickname, String avatarUrl) {
        return new UserInfoDTO(id, username, nickname, avatarUrl, null, "USER", null);
    }

    private static CommentNodeDTO node(long id, Long userId) {
        CommentNodeDTO n = new CommentNodeDTO();
        n.setId(id);
        n.setUserId(userId);
        n.setContent("c" + id);
        return n;
    }

    @Test
    void enrich_fillsUsernameAndAvatarUrl() {
        when(userClient.getById(10L)).thenReturn(Result.ok(user(10L, "alice", "Alice", "http://a/10.png")));

        CommentNodeDTO node = node(1L, 10L);
        enricher.enrich(List.of(node));

        assertThat(node.getUsername()).isEqualTo("alice");
        assertThat(node.getAvatarUrl()).isEqualTo("http://a/10.png");
    }

    @Test
    void enrich_sameUserWithinTtl_hitsFeignOnlyOnce() {
        when(userClient.getById(10L)).thenReturn(Result.ok(user(10L, "alice", "Alice", "http://a/10.png")));

        enricher.enrich(List.of(node(1L, 10L)));
        enricher.enrich(List.of(node(2L, 10L), node(3L, 10L)));

        verify(userClient, times(1)).getById(10L);
        assertThat(enricher.displayNameOf(10L)).isEqualTo("alice"); // 仍走缓存
        verify(userClient, times(1)).getById(10L);
    }

    @Test
    void enrich_feignFailure_degradesToNull_andRetriesLater() {
        when(userClient.getById(10L)).thenThrow(new RuntimeException("user-service down"));

        CommentNodeDTO node = node(1L, 10L);
        assertThatCode(() -> enricher.enrich(List.of(node))).doesNotThrowAnyException();
        assertThat(node.getUsername()).isNull();
        assertThat(node.getAvatarUrl()).isNull();

        // 失败结果不缓存：下次调用重试 Feign
        enricher.enrich(List.of(node(2L, 10L)));
        verify(userClient, times(2)).getById(10L);
    }

    @Test
    void enrich_nonOkOrEmptyResult_degradesToNull() {
        when(userClient.getById(10L)).thenReturn(Result.fail(40401, "用户不存在"));
        when(userClient.getById(11L)).thenReturn(Result.ok(null));

        CommentNodeDTO n10 = node(1L, 10L);
        CommentNodeDTO n11 = node(2L, 11L);
        CommentNodeDTO nNull = node(3L, null);
        enricher.enrich(List.of(n10, n11, nNull));

        assertThat(n10.getUsername()).isNull();
        assertThat(n11.getUsername()).isNull();
        assertThat(nNull.getUserId()).isNull();
        assertThat(nNull.getUsername()).isNull();
    }

    @Test
    void enrich_ttlExpiry_refreshesCachedEntry() {
        enricher.ttlMillis = 0; // 包内可见字段：调短 TTL 触发过期
        when(userClient.getById(10L)).thenReturn(
                Result.ok(user(10L, "alice", "Alice", "http://a/10.png")),
                Result.ok(user(10L, "alice2", "Alice2", "http://a/10_v2.png")));

        CommentNodeDTO first = node(1L, 10L);
        enricher.enrich(List.of(first));
        assertThat(first.getUsername()).isEqualTo("alice");

        CommentNodeDTO second = node(2L, 10L);
        enricher.enrich(List.of(second));
        assertThat(second.getUsername()).isEqualTo("alice2");
        assertThat(second.getAvatarUrl()).isEqualTo("http://a/10_v2.png");

        verify(userClient, times(2)).getById(10L);
    }

    @Test
    void displayNameOf_feignFailure_returnsNull() {
        when(userClient.getById(10L)).thenThrow(new RuntimeException("down"));
        assertThat(enricher.displayNameOf(10L)).isNull();
        assertThat(enricher.displayNameOf(null)).isNull();
    }

    // ------------------------------------------------------------- v2.0 批量补全

    @Test
    void enrich_prefersBatchQuery_andFillsNickname() {
        when(userClient.batchGetByIds(List.of(10L, 11L))).thenReturn(Result.ok(Map.of(
                10L, user(10L, "alice", "爱丽丝", "http://a/10.png"),
                11L, user(11L, "bob", "鲍勃", "http://a/11.png"))));

        CommentNodeDTO n1 = node(1L, 10L);
        CommentNodeDTO n2 = node(2L, 11L);
        enricher.enrich(List.of(n1, n2));

        assertThat(n1.getUsername()).isEqualTo("alice");
        assertThat(n1.getNickname()).isEqualTo("爱丽丝");
        assertThat(n1.getAvatarUrl()).isEqualTo("http://a/10.png");
        assertThat(n2.getNickname()).isEqualTo("鲍勃");
        // 批量命中：不再逐个单查
        verify(userClient, times(0)).getById(any());
    }

    @Test
    void enrich_fillsReplyToNickname_forNestedReply() {
        when(userClient.batchGetByIds(List.of(10L, 11L))).thenReturn(Result.ok(Map.of(
                10L, user(10L, "alice", "爱丽丝", null),
                11L, user(11L, "bob", null, null))));

        CommentNodeDTO reply = node(1L, 10L);
        reply.setReplyToUserId(11L);
        enricher.enrich(List.of(reply));

        assertThat(reply.getNickname()).isEqualTo("爱丽丝");
        // 被回复人无昵称时回退用户名
        assertThat(reply.getReplyToNickname()).isEqualTo("bob");
    }

    @Test
    void enrich_batchMissingUser_degradesToSingleQuery() {
        when(userClient.batchGetByIds(List.of(10L, 11L))).thenReturn(Result.ok(Map.of(
                10L, user(10L, "alice", "爱丽丝", "http://a/10.png"))));
        when(userClient.getById(11L)).thenReturn(Result.ok(user(11L, "bob", "鲍勃", null)));

        CommentNodeDTO n1 = node(1L, 10L);
        CommentNodeDTO n2 = node(2L, 11L);
        enricher.enrich(List.of(n1, n2));

        assertThat(n1.getNickname()).isEqualTo("爱丽丝");
        assertThat(n2.getNickname()).isEqualTo("鲍勃");
        verify(userClient, times(1)).getById(11L);
    }

    @Test
    void enrich_batchFeignFailure_degradesToSingleQueries() {
        when(userClient.batchGetByIds(any())).thenThrow(new RuntimeException("down"));
        when(userClient.getById(10L)).thenReturn(Result.ok(user(10L, "alice", "爱丽丝", "http://a/10.png")));

        CommentNodeDTO node = node(1L, 10L);
        assertThatCode(() -> enricher.enrich(List.of(node))).doesNotThrowAnyException();
        assertThat(node.getNickname()).isEqualTo("爱丽丝");
    }
}
