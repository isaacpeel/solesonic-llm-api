package com.solesonic.service.model3d;

import com.solesonic.exception.model3d.Model3dServiceException;
import com.solesonic.model.model3d.Generated3dModel;
import com.solesonic.repository.model3d.Generated3dModelRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Which messages a chat's 3D models belong to. The models themselves are solesonic-3d-generation's: what the client is shown of one is
 * passed on from there, unread.
 */
@Service
public class Generated3dModelService {
    private static final Logger log = LoggerFactory.getLogger(Generated3dModelService.class);

    static final String MODEL_ID = "modelId";

    private final Generated3dModelRepository generated3dModelRepository;
    private final Model3dServiceClient model3dServiceClient;

    public Generated3dModelService(Generated3dModelRepository generated3dModelRepository, Model3dServiceClient model3dServiceClient) {
        this.generated3dModelRepository = generated3dModelRepository;
        this.model3dServiceClient = model3dServiceClient;
    }

    /**
     * Records models that were started for a chat, in this order. {@link #bind} gives them their message.
     */
    @Transactional
    public void record(UUID userId, UUID chatId, List<UUID> modelIds) {
        ZonedDateTime created = ZonedDateTime.now();
        List<Generated3dModel> generated3dModels = new ArrayList<>();

        for (UUID modelId : modelIds) {
            Generated3dModel generated3dModel = new Generated3dModel();
            generated3dModel.setId(modelId);
            generated3dModel.setUserId(userId);
            generated3dModel.setChatId(chatId);
            //A microsecond apart, which is what the column holds, so that history keeps the order of a design's pieces.
            generated3dModel.setCreated(created.plusNanos(1000L * generated3dModels.size()));
            generated3dModels.add(generated3dModel);
        }

        generated3dModelRepository.saveAll(generated3dModels);
    }

    /**
     * The models of a conversation by the message they are shown on, for hydrating history.
     */
    public Map<UUID, List<Map<String, Object>>> byMessageId(UUID chatId) {
        List<Generated3dModel> generated3dModels = generated3dModelRepository.findBoundByChatId(chatId);
        Map<UUID, Map<String, Object>> summaries = summaries(generated3dModels.stream().map(Generated3dModel::getId).toList());

        return generated3dModels.stream()
                .filter(generated3dModel -> summaries.containsKey(generated3dModel.getId()))
                .collect(Collectors.groupingBy(Generated3dModel::getChatMessageId,
                        Collectors.mapping(generated3dModel -> summaries.get(generated3dModel.getId()), Collectors.toList())));
    }

    /**
     * Models requested since a turn began: what that turn's {@code RUN_FINISHED} payload carries.
     */
    public List<Map<String, Object>> forChatSince(UUID chatId, ZonedDateTime since) {
        return summariesOf(generated3dModelRepository.findByChatIdSince(chatId, since).stream().map(Generated3dModel::getId).toList());
    }

    /**
     * These models as the client reads them, in this order. Ones that are gone are left out.
     */
    public List<Map<String, Object>> summariesOf(List<UUID> modelIds) {
        Map<UUID, Map<String, Object>> summaries = summaries(modelIds);

        return modelIds.stream().filter(summaries::containsKey).map(summaries::get).toList();
    }

    /**
     * While the service can't be reached a model is only its id, which is enough for the client to ask for the rest later.
     */
    private Map<UUID, Map<String, Object>> summaries(List<UUID> modelIds) {
        if (modelIds.isEmpty()) {
            return Map.of();
        }

        try {
            Map<UUID, Map<String, Object>> summaries = new HashMap<>();

            for (Map<String, Object> summary : model3dServiceClient.models(modelIds)) {
                summaries.put(UUID.fromString(String.valueOf(summary.get(MODEL_ID))), summary);
            }

            return summaries;
        } catch (Model3dServiceException _) {
            log.warn("{} 3D model(s) are shown without their state for now", modelIds.size());

            return modelIds.stream().collect(Collectors.toMap(Function.identity(), modelId -> Map.of(MODEL_ID, modelId)));
        }
    }

    /**
     * The user's finished models of this conversation, newest first; none while the service can't be reached.
     */
    public List<Model3dServiceClient.ChatModel> completedForChat(UUID chatId, UUID userId) {
        if (!generated3dModelRepository.existsByChatId(chatId)) {
            return List.of();
        }

        try {
            return model3dServiceClient.chatModels(chatId, userId);
        } catch (Model3dServiceException _) {
            log.warn("The 3D models of chat {} are not known right now", chatId);

            return List.of();
        }
    }

    /**
     * Attaches every unbound model of this chat to the assistant turn that has just been written.
     */
    @Transactional
    public void bind(UUID chatId, UUID chatMessageId) {
        int bound = generated3dModelRepository.bind(chatId, chatMessageId);

        if (bound > 0) {
            log.info("Bound {} generated 3D model(s) to chat message {}", bound, chatMessageId);
        }
    }

    /**
     * A model its owner or an admin deleted: its message no longer shows it.
     */
    @Transactional
    public void forget(UUID modelId) {
        generated3dModelRepository.deleteById(modelId);
    }

    /**
     * Discards every model of a conversation that is being deleted, with its files. Not user-scoped: the caller has
     * established that the conversation may be deleted.
     */
    @Transactional
    public void deleteForChat(UUID chatId) {
        deleteAll(generated3dModelRepository.findByChatId(chatId), "chat " + chatId);
    }

    /**
     * Discards every model of a message that is being deleted, with its files.
     */
    @Transactional
    public void deleteForChatMessage(UUID chatMessageId) {
        deleteAll(generated3dModelRepository.findByChatMessageId(chatMessageId), "chat message " + chatMessageId);
    }

    /**
     * The chat goes even when the service can't be reached. Its models then stay in their owner's gallery, to be deleted there.
     */
    private void deleteAll(List<Generated3dModel> generated3dModels, String owner) {
        if (generated3dModels.isEmpty()) {
            return;
        }

        generated3dModelRepository.deleteAll(generated3dModels);

        try {
            generated3dModels.forEach(generated3dModel -> model3dServiceClient.delete(generated3dModel.getId()));
            log.info("Deleted {} generated 3D model(s) of {}", generated3dModels.size(), owner);
        } catch (Model3dServiceException model3dServiceException) {
            log.error("Not every 3D model of {} was deleted from the 3D service: {}", owner, model3dServiceException.getMessage());
        }
    }
}
