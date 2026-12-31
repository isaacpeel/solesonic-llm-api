package com.solesonic.service.a2a;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Which agent a chat's next message belongs to. An agent whose A2A task is input-required waits for the user, so the message is
 * its answer: the task is open, and one chat has at most one. Once the task is finished the router decides, and it is told which
 * agent wrote the last reply, because "close the first two" goes on with that.
 * <p>
 * Both are forgotten a day after they were last set. The agent keeps its own side of the conversation (its checkpoint).
 */
@Service
public class OpenTasks {
    private static final Logger log = LoggerFactory.getLogger(OpenTasks.class);

    private static final String TASK_KEY_PREFIX = "chat:a2a:open-task:";
    private static final String LAST_AGENT_KEY_PREFIX = "chat:a2a:last-agent:";
    private static final Duration TTL = Duration.ofHours(24);

    /** An agent's name has no space in it (LiteLlmAgentDiscovery). */
    private static final String SEPARATOR = " ";

    private final ReactiveStringRedisTemplate redisTemplate;

    public OpenTasks(ReactiveStringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public record OpenTask(String agentName, String taskId) {
    }

    public Mono<Void> open(UUID chatId, String agentName, String taskId) {
        log.debug("Task '{}' of agent '{}' waits for the user in chat {}", taskId, agentName, chatId);

        return redisTemplate.opsForValue()
                .set(taskKey(chatId), agentName + SEPARATOR + taskId, TTL)
                .then();
    }

    public Mono<Optional<OpenTask>> of(UUID chatId) {
        return redisTemplate.opsForValue()
                .get(taskKey(chatId))
                .map(value -> value.split(SEPARATOR, 2))
                .filter(parts -> parts.length == 2)
                .map(parts -> Optional.of(new OpenTask(parts[0], parts[1])))
                .defaultIfEmpty(Optional.empty());
    }

    /**
     * Closes the chat's open task if it is this agent's: another agent that answers one message in between leaves it open.
     */
    public Mono<Void> close(UUID chatId, String agentName) {
        return of(chatId)
                .filter(openTask -> openTask.filter(task -> task.agentName().equals(agentName)).isPresent())
                .flatMap(_ -> redisTemplate.delete(taskKey(chatId)))
                .then();
    }

    /**
     * Notes that the chat's latest reply is this agent's.
     */
    public Mono<Void> answeredBy(UUID chatId, String agentName) {
        return redisTemplate.opsForValue()
                .set(lastAgentKey(chatId), agentName, TTL)
                .then();
    }

    /**
     * Notes that the chat's latest reply is no agent's.
     */
    public Mono<Void> answeredByChatModel(UUID chatId) {
        return redisTemplate.delete(lastAgentKey(chatId)).then();
    }

    public Mono<Optional<String>> lastAgent(UUID chatId) {
        return redisTemplate.opsForValue()
                .get(lastAgentKey(chatId))
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty());
    }

    public Mono<Void> forget(UUID chatId) {
        return redisTemplate.delete(taskKey(chatId), lastAgentKey(chatId)).then();
    }

    private static String taskKey(UUID chatId) {
        return TASK_KEY_PREFIX + chatId;
    }

    private static String lastAgentKey(UUID chatId) {
        return LAST_AGENT_KEY_PREFIX + chatId;
    }
}
