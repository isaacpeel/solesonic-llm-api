package com.solesonic.service.memory;

import com.solesonic.model.memory.MemoryKind;
import com.solesonic.model.memory.MemoryStatus;
import com.solesonic.model.memory.UserMemory;
import com.solesonic.repository.memory.UserMemoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ExpertMemoriesTest {
    private static final UUID USER_ID = UUID.randomUUID();
    private static final Set<String> AGENTS = Set.of("experts", "tv");

    private final UserMemoryRepository repository = mock(UserMemoryRepository.class);
    private final ExpertMemories expertMemories = new ExpertMemories(repository, AGENTS, true);

    private static UserMemory memory(MemoryKind kind, String content, double confidence) {
        UserMemory memory = new UserMemory();
        memory.setId(UUID.randomUUID());
        memory.setUserId(USER_ID);
        memory.setKind(kind);
        memory.setStatus(MemoryStatus.ACTIVE);
        memory.setContent(content);
        memory.setConfidence(confidence);
        memory.setLastConfirmed(ZonedDateTime.now());
        return memory;
    }

    private void active(UserMemory... memories) {
        when(repository.findByUserIdAndStatusInOrderByCreatedAsc(USER_ID, Set.of(MemoryStatus.ACTIVE)))
                .thenReturn(List.of(memories));
    }

    @Test
    void anExpertGetsTheUsersActiveMemoriesOfEveryKindBestFirst() {
        active(memory(MemoryKind.FACT, "Has seen\n Severance", 0.7), memory(MemoryKind.INSTRUCTION, "Keep it short", 0.9));

        assertThat(expertMemories.metadataFor("tv", USER_ID)).isEqualTo(Map.of(ExpertMemories.METADATA_KEY, List.of(
                Map.of("kind", "INSTRUCTION", "text", "Keep it short"),
                Map.of("kind", "FACT", "text", "Has seen Severance"))));
    }

    @Test
    void nothingIsReadForAnotherAgentWithoutAUserOrWithMemoryOff() {
        assertThat(expertMemories.metadataFor("log", USER_ID)).isEmpty();
        assertThat(expertMemories.metadataFor("tv", null)).isEmpty();
        assertThat(new ExpertMemories(repository, AGENTS, false).metadataFor("tv", USER_ID)).isEmpty();
        verifyNoInteractions(repository);
    }

    @Test
    void aUserWithNoMemoriesSendsNoField() {
        active();

        assertThat(expertMemories.metadataFor("tv", USER_ID)).isEmpty();
    }

    @Test
    void whatIsPastTheLimitIsLeftOut() {
        String half = "x".repeat(ExpertMemories.MAX_CHARACTERS / 2);
        active(memory(MemoryKind.FACT, half, 0.9), memory(MemoryKind.FACT, half, 0.8), memory(MemoryKind.FACT, "last", 0.7));

        assertThat((List<?>) expertMemories.metadataFor("tv", USER_ID).get(ExpertMemories.METADATA_KEY)).hasSize(2);
    }

    @Test
    void aFailureLeavesTheQuestionWithoutMemories() {
        when(repository.findByUserIdAndStatusInOrderByCreatedAsc(USER_ID, Set.of(MemoryStatus.ACTIVE)))
                .thenThrow(new DataAccessResourceFailureException("down"));

        assertThat(expertMemories.metadataFor("tv", USER_ID)).isEmpty();
    }
}
