package com.blog.comment.mq;

import com.blog.contract.event.CommentEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import static org.mockito.Mockito.verify;

/** 事件生产者路由键的纯 Mockito 单测（不连 RabbitMQ）。 */
@ExtendWith(MockitoExtension.class)
class CommentEventPublisherTest {

    @Mock
    private RabbitTemplate rabbitTemplate;

    @InjectMocks
    private CommentEventPublisher publisher;

    @Test
    void createdEvent_sentToBlogTopicExchangeWithCommentCreatedRoutingKey() {
        CommentEvent event = new CommentEvent(CommentEvent.Action.CREATED, 55L, 1L,
                "Hello World", 7L, "bob", "nice post");

        publisher.publish(event);

        verify(rabbitTemplate).convertAndSend("blog.topic", "comment.created", event);
    }

    @Test
    void approvedEvent_sentWithCommentApprovedRoutingKey() {
        CommentEvent event = new CommentEvent(CommentEvent.Action.APPROVED, 55L, 1L,
                "Hello World", 7L, "bob", "nice post");

        publisher.publish(event);

        verify(rabbitTemplate).convertAndSend("blog.topic", "comment.approved", event);
    }

    @Test
    void hiddenEvent_sentWithCommentHiddenRoutingKey() {
        CommentEvent event = new CommentEvent();
        event.setAction(CommentEvent.Action.HIDDEN);
        event.setCommentId(55L);

        publisher.publish(event);

        verify(rabbitTemplate).convertAndSend("blog.topic", "comment.hidden", event);
    }

    @Test
    void deletedEvent_sentWithCommentDeletedRoutingKey() {
        CommentEvent event = new CommentEvent();
        event.setAction(CommentEvent.Action.DELETED);
        event.setCommentId(55L);

        publisher.publish(event);

        verify(rabbitTemplate).convertAndSend("blog.topic", "comment.deleted", event);
    }
}
