package com.solesonic.service.pipeline;

import com.solesonic.model.chat.group.ChatGroup;
import com.solesonic.model.chat.history.Chat;
import com.solesonic.repository.chat.ChatGroupRepository;
import com.solesonic.repository.chat.ChatRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DeploymentChatServiceTest {
    private static final UUID USER = UUID.randomUUID();
    private static final UUID CHAT = UUID.randomUUID();
    private static final UUID GROUP = UUID.randomUUID();

    private final ChatRepository chatRepository = mock(ChatRepository.class);
    private final ChatGroupRepository chatGroupRepository = mock(ChatGroupRepository.class);
    private final DeploymentChatService service = new DeploymentChatService(chatRepository, chatGroupRepository);
    private final Chat chat = new Chat();

    @BeforeEach
    void chatExists() {
        chat.setId(CHAT);
        chat.setUserId(USER);
        when(chatRepository.findById(CHAT)).thenReturn(Optional.of(chat));
    }

    private static ChatGroup group(String name) {
        ChatGroup chatGroup = new ChatGroup();
        chatGroup.setId(GROUP);
        chatGroup.setName(name);
        return chatGroup;
    }

    @Test
    void theFirstDeploymentChatCreatesTheGroup() {
        when(chatGroupRepository.findByUserId(USER)).thenReturn(List.of());
        when(chatGroupRepository.save(any())).thenReturn(group("Deployments"));

        service.file(CHAT);

        ArgumentCaptor<ChatGroup> created = ArgumentCaptor.captor();
        verify(chatGroupRepository).save(created.capture());
        assertThat(created.getValue().getName()).isEqualTo("Deployments");
        assertThat(created.getValue().getUserId()).isEqualTo(USER);
        verify(chatRepository).fileUngrouped(CHAT, GROUP);
    }

    @Test
    void laterOnesJoinIt() {
        when(chatGroupRepository.findByUserId(USER)).thenReturn(List.of(group("deployments")));

        service.file(CHAT);

        verify(chatGroupRepository, never()).save(any());
        verify(chatRepository).fileUngrouped(CHAT, GROUP);
    }

    @Test
    void aChatInAnotherGroupStaysThere() {
        chat.setChatGroupId(UUID.randomUUID());

        service.file(CHAT);

        verifyNoInteractions(chatGroupRepository);
        verify(chatRepository, never()).fileUngrouped(any(), any());
    }
}
