package com.blog.notification.config;

import com.blog.contract.event.ArticleEvent;
import com.blog.contract.event.CommentEvent;
import com.blog.contract.event.InteractionEvent;
import com.blog.contract.event.ReportEvent;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.support.converter.MessageConverter;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 RabbitConfig（契约 v2.0）：7 个业务 routing key 全部绑定到 notification.q；
 * Jackson2JsonMessageConverter 可基于真实 __TypeId__ 头正确反序列化四类契约事件。
 */
class RabbitConfigTest {

    private final RabbitConfig config = new RabbitConfig();
    private final MessageConverter converter = config.jacksonMessageConverter();

    @Test
    void queue_bindsAllSevenRoutingKeys() {
        var queue = config.notificationQueue();
        var topic = config.blogTopicExchange();

        List<String> expectedKeys = List.of(
                RabbitConfig.ROUTING_KEY_COMMENT_CREATED,
                RabbitConfig.ROUTING_KEY_ARTICLE_PUBLISHED,
                RabbitConfig.ROUTING_KEY_ARTICLE_TAKEDOWN,
                RabbitConfig.ROUTING_KEY_INTERACTION_LIKED,
                RabbitConfig.ROUTING_KEY_INTERACTION_FAVORITED,
                RabbitConfig.ROUTING_KEY_INTERACTION_FOLLOWED,
                RabbitConfig.ROUTING_KEY_REPORT_HANDLED);

        for (String key : expectedKeys) {
            Binding binding = switch (key) {
                case RabbitConfig.ROUTING_KEY_COMMENT_CREATED ->
                        config.commentCreatedBinding(queue, topic);
                case RabbitConfig.ROUTING_KEY_ARTICLE_PUBLISHED ->
                        config.articlePublishedBinding(queue, topic);
                case RabbitConfig.ROUTING_KEY_ARTICLE_TAKEDOWN ->
                        config.articleTakedownBinding(queue, topic);
                case RabbitConfig.ROUTING_KEY_INTERACTION_LIKED ->
                        config.interactionLikedBinding(queue, topic);
                case RabbitConfig.ROUTING_KEY_INTERACTION_FAVORITED ->
                        config.interactionFavoritedBinding(queue, topic);
                case RabbitConfig.ROUTING_KEY_INTERACTION_FOLLOWED ->
                        config.interactionFollowedBinding(queue, topic);
                default -> config.reportHandledBinding(queue, topic);
            };
            assertEquals(RabbitConfig.QUEUE_NOTIFICATION, binding.getDestination());
            assertEquals(RabbitConfig.EXCHANGE_BLOG_TOPIC, binding.getExchange());
            assertEquals(key, binding.getRoutingKey());
        }
    }

    @Test
    void queue_declaresDeadLetterPolicy() {
        var queue = config.notificationQueue();
        assertEquals(RabbitConfig.EXCHANGE_BLOG_DLX, queue.getArguments().get("x-dead-letter-exchange"));
        assertEquals(RabbitConfig.ROUTING_KEY_DEAD, queue.getArguments().get("x-dead-letter-routing-key"));
    }

    @Test
    void deadLetterBinding_routesNotificationDeadToDlq() {
        var dlq = config.notificationDlq();
        var dlx = config.blogDlxExchange();

        Binding binding = config.deadLetterBinding(dlq, dlx);

        assertEquals(RabbitConfig.QUEUE_NOTIFICATION_DLQ, binding.getDestination());
        assertEquals(RabbitConfig.EXCHANGE_BLOG_DLX, binding.getExchange());
        assertEquals(RabbitConfig.ROUTING_KEY_DEAD, binding.getRoutingKey());
    }

    @Test
    void roundTrip_commentEvent_withTypeIdHeader() {
        CommentEvent src = new CommentEvent();
        src.setAction(CommentEvent.Action.CREATED);
        src.setCommentId(100L);
        src.setArticleId(20L);
        src.setArticleTitle("Spring Cloud 实践");
        src.setArticleAuthorId(9L);
        src.setParentId(null);
        src.setReplyToUserId(7L);
        src.setUserId(5L);
        src.setUsername("alice");
        src.setContentSnippet("写得很清晰");

        Message msg = converter.toMessage(src, new MessageProperties());
        assertEquals(CommentEvent.class.getName(), msg.getMessageProperties().getHeader("__TypeId__"));

        Object converted = converter.fromMessage(msg);
        CommentEvent out = assertInstanceOf(CommentEvent.class, converted);
        assertEquals(100L, out.getCommentId());
        assertEquals(20L, out.getArticleId());
        assertEquals(9L, out.getArticleAuthorId());
        assertEquals(7L, out.getReplyToUserId());
        assertEquals("alice", out.getUsername());
    }

    @Test
    void roundTrip_articleEvent_withTypeIdHeader() {
        ArticleEvent src = new ArticleEvent();
        src.setAction(ArticleEvent.Action.TAKEDOWN);
        src.setId(42L);
        src.setTitle("违规文章");
        src.setSummary("摘要");
        src.setAuthorId(9L);
        src.setReason("含违规内容");
        src.setTags(List.of("java", "k8s"));
        src.setUpdatedAt(LocalDateTime.of(2026, 12, 26, 12, 0));

        Message msg = converter.toMessage(src, new MessageProperties());
        assertEquals(ArticleEvent.class.getName(), msg.getMessageProperties().getHeader("__TypeId__"));

        Object converted = converter.fromMessage(msg);
        ArticleEvent out = assertInstanceOf(ArticleEvent.class, converted);
        assertEquals(ArticleEvent.Action.TAKEDOWN, out.getAction());
        assertEquals(42L, out.getId());
        assertEquals(9L, out.getAuthorId());
        assertEquals("含违规内容", out.getReason());
        assertEquals(List.of("java", "k8s"), out.getTags());
    }

    @Test
    void roundTrip_interactionEvent_withTypeIdHeader() {
        InteractionEvent src = new InteractionEvent(
                InteractionEvent.Action.LIKED, 5L, "alice", 9L, 42L, "新文章", 3L,
                LocalDateTime.of(2026, 12, 26, 12, 0));

        Message msg = converter.toMessage(src, new MessageProperties());
        assertEquals(InteractionEvent.class.getName(), msg.getMessageProperties().getHeader("__TypeId__"));

        Object converted = converter.fromMessage(msg);
        InteractionEvent out = assertInstanceOf(InteractionEvent.class, converted);
        assertEquals(InteractionEvent.Action.LIKED, out.getAction());
        assertEquals(5L, out.getActorId());
        assertEquals(9L, out.getTargetUserId());
        assertEquals(42L, out.getArticleId());
        assertEquals(3L, out.getCurrentCount());
    }

    @Test
    void roundTrip_reportEvent_withTypeIdHeader() {
        ReportEvent src = new ReportEvent(1L, 5L, "ARTICLE", 42L, "RESOLVED",
                "TAKEDOWN_ARTICLE", "已核实违规", LocalDateTime.of(2026, 12, 26, 12, 0));

        Message msg = converter.toMessage(src, new MessageProperties());
        assertEquals(ReportEvent.class.getName(), msg.getMessageProperties().getHeader("__TypeId__"));

        Object converted = converter.fromMessage(msg);
        ReportEvent out = assertInstanceOf(ReportEvent.class, converted);
        assertEquals(1L, out.getReportId());
        assertEquals(5L, out.getReporterId());
        assertEquals("RESOLVED", out.getStatus());
        assertEquals("TAKEDOWN_ARTICLE", out.getHandleAction());
        assertTrue(out.getOccurredAt() != null);
    }
}
