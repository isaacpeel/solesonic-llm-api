package com.solesonic.service.pipeline;

import com.solesonic.model.chat.group.ChatGroup;
import com.solesonic.model.chat.history.Chat;
import com.solesonic.repository.chat.ChatGroupRepository;
import com.solesonic.repository.chat.ChatRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * Files the chats that use the deploy tools under their owner's "Deployments" group. A tool call has no request, so this
 * goes by the chat's own user instead of through {@code ChatGroupService}.
 */
@Service
public class DeploymentChatService {
    static final String GROUP_NAME = "Deployments";

    private final ChatRepository chatRepository;
    private final ChatGroupRepository chatGroupRepository;

    public DeploymentChatService(ChatRepository chatRepository, ChatGroupRepository chatGroupRepository) {
        this.chatRepository = chatRepository;
        this.chatGroupRepository = chatGroupRepository;
    }

    /** Creates the group the first time. A chat that is already in a group stays there. */
    @Transactional
    public void file(UUID chatId) {
        chatRepository.findById(chatId)
                .filter(chat -> chat.getChatGroupId() == null)
                .map(Chat::getUserId)
                .ifPresent(userId -> chatRepository.fileUngrouped(chatId, deployments(userId)));
    }

    private UUID deployments(UUID userId) {
        return chatGroupRepository.findByUserId(userId).stream()
                .filter(chatGroup -> GROUP_NAME.equalsIgnoreCase(chatGroup.getName()))
                .findFirst()
                .map(ChatGroup::getId)
                .orElseGet(() -> {
                    ChatGroup chatGroup = new ChatGroup();
                    chatGroup.setUserId(userId);
                    chatGroup.setName(GROUP_NAME);
                    chatGroup.setTimestamp(ZonedDateTime.now());
                    return chatGroupRepository.save(chatGroup).getId();
                });
    }
}
