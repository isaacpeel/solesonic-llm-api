package com.solesonic.service.a2a;

import com.solesonic.service.a2a.OpenTasks.OpenTask;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpenTasksTest {

    private final UUID chatId = UUID.randomUUID();
    private final String taskKey = "chat:a2a:open-task:" + chatId;
    private final String lastAgentKey = "chat:a2a:last-agent:" + chatId;

    @Mock
    private ReactiveStringRedisTemplate redisTemplate;

    @Mock
    private ReactiveValueOperations<String, String> values;

    private OpenTasks openTasks;

    @BeforeEach
    void setUp() {
        openTasks = new OpenTasks(redisTemplate);
        lenient().when(redisTemplate.opsForValue()).thenReturn(values);
    }

    @Test
    void anOpenTaskIsKeptForADayWithItsAgent() {
        when(values.set(taskKey, "jira task-1", Duration.ofHours(24))).thenReturn(Mono.just(true));
        openTasks.open(chatId, "jira", "task-1").block();

        when(values.get(taskKey)).thenReturn(Mono.just("jira task-1"));
        assertThat(openTasks.of(chatId).block()).contains(new OpenTask("jira", "task-1"));
    }

    @Test
    void aChatWithoutOneHasNone() {
        when(values.get(taskKey)).thenReturn(Mono.empty());

        assertThat(openTasks.of(chatId).block()).isEqualTo(Optional.empty());
    }

    /** "/news" in the middle of a Jira interview finishes its own task, not Jira's. */
    @Test
    void anAgentClosesOnlyItsOwnTask() {
        when(values.get(taskKey)).thenReturn(Mono.just("jira task-1"));
        openTasks.close(chatId, "news").block();
        verify(redisTemplate, never()).delete(anyString());

        when(redisTemplate.delete(taskKey)).thenReturn(Mono.just(1L));
        openTasks.close(chatId, "jira").block();
        verify(redisTemplate).delete(taskKey);
    }

    @Test
    void theLastAgentIsNotedUntilTheChatModelAnswers() {
        when(values.set(lastAgentKey, "github", Duration.ofHours(24))).thenReturn(Mono.just(true));
        openTasks.answeredBy(chatId, "github").block();

        when(values.get(lastAgentKey)).thenReturn(Mono.just("github"));
        assertThat(openTasks.lastAgent(chatId).block()).contains("github");

        when(redisTemplate.delete(lastAgentKey)).thenReturn(Mono.just(1L));
        openTasks.answeredByChatModel(chatId).block();
        verify(redisTemplate).delete(lastAgentKey);
    }
}
