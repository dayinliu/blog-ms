package com.blog.interaction.mq;

import com.blog.contract.event.InteractionEvent;
import com.blog.contract.event.ReportEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** 事件生产者路由键与发送容错的纯 Mockito 单测（不连 RabbitMQ）。 */
@ExtendWith(MockitoExtension.class)
class InteractionEventPublisherTest {

    @Mock
    private RabbitTemplate rabbitTemplate;

    @InjectMocks
    private InteractionEventPublisher publisher;

    private static InteractionEvent event(InteractionEvent.Action action) {
        return new InteractionEvent(action, 7L, "bob", 5L, 100L, "Hello", 1L, LocalDateTime.now());
    }

    @ParameterizedTest
    @CsvSource({
            "LIKED, interaction.liked",
            "UNLIKED, interaction.unliked",
            "FAVORITED, interaction.favorited",
            "UNFAVORITED, interaction.unfavorited",
            "FOLLOWED, interaction.followed",
            "UNFOLLOWED, interaction.unfollowed"
    })
    void interactionEvents_routeToBlogTopicWithContractKeys(InteractionEvent.Action action, String routingKey) {
        InteractionEvent event = event(action);

        publisher.publish(event);

        verify(rabbitTemplate).convertAndSend("blog.topic", routingKey, event);
    }

    @Test
    void reportHandledEvent_routesWithReportHandledKey() {
        ReportEvent event = new ReportEvent(11L, 7L, "ARTICLE", 100L, "RESOLVED",
                "TAKEDOWN_ARTICLE", "violation", LocalDateTime.now());

        publisher.publishHandled(event);

        verify(rabbitTemplate).convertAndSend("blog.topic", "report.handled", event);
    }

    @Test
    void mqFailureIsSwallowedSoPersistedDataIsNotRolledBack() {
        doThrow(new RuntimeException("broker down"))
                .when(rabbitTemplate).convertAndSend(any(String.class), any(String.class), any(Object.class));

        assertDoesNotThrow(() -> publisher.publish(event(InteractionEvent.Action.LIKED)));
        assertDoesNotThrow(() -> publisher.publishHandled(new ReportEvent()));
    }

    @Test
    void eventWithoutActionIsDroppedQuietly() {
        publisher.publish(new InteractionEvent());

        verifyNoInteractions(rabbitTemplate);
    }
}
