package com.solesonic.service.memory;

import com.solesonic.model.memory.MemoryStatus;
import com.solesonic.model.memory.UserMemory;
import com.solesonic.repository.memory.UserMemoryRepository;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What an expert agent is told of the user's memories: all the active ones, as message metadata. The agent side picks
 * those that apply to the question ({@code a2a_service.memories} in solesonic-agents); a similarity search here would
 * miss "has seen Severance" for "what should I watch tonight?".
 * <p>
 * Only the agents in {@code solesonic.experts.memory-agents} get them. A failure never fails the question: it is asked
 * without memories. Their text is never logged.
 */
@Service
public class ExpertMemories {
    private static final Logger log = LoggerFactory.getLogger(ExpertMemories.class);

    public static final String METADATA_KEY = "solesonic/memories";

    /**
     * The agents refuse a request body over 64 KB, and keep no more than this themselves.
     */
    static final int MAX_CHARACTERS = 12_000;

    private final UserMemoryRepository userMemoryRepository;
    private final Set<String> agents;
    private final boolean injectionEnabled;

    public ExpertMemories(UserMemoryRepository userMemoryRepository,
                          @Value("${solesonic.experts.memory-agents}") Set<String> agents,
                          @Value("${solesonic.llm.memory.injection.enabled}") boolean injectionEnabled) {
        this.userMemoryRepository = userMemoryRepository;
        this.agents = agents;
        this.injectionEnabled = injectionEnabled;
    }

    /**
     * The metadata to add to a message to {@code agentName} for {@code userId}; empty when there is nothing to send.
     */
    public Map<String, Object> metadataFor(String agentName, @Nullable UUID userId) {
        if (!injectionEnabled || userId == null || !agents.contains(agentName)) {
            return Map.of();
        }

        List<UserMemory> active;

        try {
            active = userMemoryRepository.findByUserIdAndStatusInOrderByCreatedAsc(userId, Set.of(MemoryStatus.ACTIVE));
        } catch (RuntimeException exception) {
            log.warn("Could not read memories for user {}, asking '{}' without them ({})", userId, agentName,
                    exception.getClass().getSimpleName());
            return Map.of();
        }

        List<Map<String, String>> memories = new ArrayList<>();
        int characters = 0;

        for (UserMemory memory : active.stream().sorted(MemoryRanking.highestFirst(ZonedDateTime.now())).toList()) {
            String text = StringUtils.normalizeSpace(memory.getContent());
            characters += text.length();

            if (characters > MAX_CHARACTERS) {
                break;
            }

            memories.add(Map.of("kind", memory.getKind().name(), "text", text));
        }

        if (memories.isEmpty()) {
            return Map.of();
        }

        log.info("Sending {} memory(ies) of user {} with the question to '{}'", memories.size(), userId, agentName);

        return Map.of(METADATA_KEY, List.copyOf(memories));
    }
}
