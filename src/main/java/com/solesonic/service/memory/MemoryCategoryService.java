package com.solesonic.service.memory;

import com.solesonic.model.llm.LlmApiKey;
import com.solesonic.model.memory.MemoryCategorisation;
import com.solesonic.model.memory.MemoryCategorisation.CategorisedMemory;
import com.solesonic.model.memory.MemoryCategoryPath;
import com.solesonic.repository.memory.MemoryCategoryRepository;
import com.solesonic.repository.memory.MemoryCategoryRepository.UncategorisedMemory;
import com.solesonic.service.llm.LlmCredentialScope;
import com.solesonic.service.llm.UserLlmKeyService;
import com.solesonic.util.PromptQuoting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.solesonic.config.openai.MemoryOpenAiConfig.MEMORY_CHAT_MODEL;

/**
 * Gives each live memory one to five categories, off the request path and however the memory was
 * created, and again whenever its text changes.
 * <p>
 * One call is made per user, on that user's key. The model is shown that user's memories and
 * categories and the ones administrators added, never another user's: a path can itself say something
 * about a person.
 */
@Service
public class MemoryCategoryService {
    private static final Logger log = LoggerFactory.getLogger(MemoryCategoryService.class);

    private static final int MAX_CATEGORIES = 5;

    private final MemoryCategoryRepository memoryCategoryRepository;
    private final UserLlmKeyService userLlmKeyService;
    private final ChatClient memoryChatClient;
    private final String categoryPrompt;
    private final int batchSize;
    private final int maxAttempts;

    public MemoryCategoryService(MemoryCategoryRepository memoryCategoryRepository,
                                 UserLlmKeyService userLlmKeyService,
                                 @Qualifier(MEMORY_CHAT_MODEL) ChatModel memoryChatModel,
                                 @Value("classpath:prompts/memory-category-prompt.st") Resource categoryPromptResource,
                                 @Value("${solesonic.llm.memory.category.batch-size}") int batchSize,
                                 @Value("${solesonic.llm.memory.category.max-attempts}") int maxAttempts) {
        this.memoryCategoryRepository = memoryCategoryRepository;
        this.userLlmKeyService = userLlmKeyService;
        this.memoryChatClient = ChatClient.create(memoryChatModel);
        this.categoryPrompt = read(categoryPromptResource);
        this.batchSize = batchSize;
        this.maxAttempts = maxAttempts;
    }

    /**
     * Categorises the next {@code batch-size} memories that wait for it. One user's failure does not
     * stop the others.
     *
     * @return how many memories were given categories
     */
    public int categoriseWaiting() {
        Map<UUID, List<UncategorisedMemory>> waitingByUser = memoryCategoryRepository.findUncategorised(batchSize, maxAttempts)
                .stream()
                .collect(Collectors.groupingBy(UncategorisedMemory::userId, LinkedHashMap::new, Collectors.toList()));

        int saved = 0;

        for (Map.Entry<UUID, List<UncategorisedMemory>> userWaiting : waitingByUser.entrySet()) {
            try {
                saved += categorise(userWaiting.getKey(), userWaiting.getValue());
            } catch (RuntimeException exception) {
                log.warn("Could not store categories for user {}, retrying next tick ({})",
                        userWaiting.getKey(), exception.getClass().getSimpleName());
            }
        }

        return saved;
    }

    private int categorise(UUID userId, List<UncategorisedMemory> memories) {
        String request = render(memories, knownPaths(userId));
        Map<String, List<String>> proposed;

        try {
            Optional<LlmApiKey> llmApiKey = userLlmKeyService.findKey(userId);

            if (llmApiKey.isEmpty()) {
                log.debug("Leaving {} memory(ies) of user {} uncategorised: they have no model key", memories.size(), userId);
                return 0;
            }

            proposed = LlmCredentialScope.asUser(llmApiKey.get(), () -> ask(request));
        } catch (RuntimeException exception) {
            log.warn("Could not categorise {} memory(ies) of user {} ({})",
                    memories.size(), userId, exception.getClass().getSimpleName());
            log.debug("Categorising failure for user {}", userId, exception);

            memoryCategoryRepository.recordFailure(memories);
            return 0;
        }

        List<UncategorisedMemory> unanswered = new ArrayList<>();
        int saved = 0;

        for (UncategorisedMemory memory : memories) {
            List<String> paths = accepted(proposed.getOrDefault(memory.id().toString(), List.of()));

            if (paths.isEmpty()) {
                unanswered.add(memory);
            } else if (memoryCategoryRepository.save(memory, paths)) {
                saved++;
            }
        }

        if (!unanswered.isEmpty()) {
            memoryCategoryRepository.recordFailure(unanswered);
        }

        log.info("Categorised {} of {} memory(ies) of user {}", saved, memories.size(), userId);

        return saved;
    }

    private Set<String> knownPaths(UUID userId) {
        Set<String> paths = new LinkedHashSet<>(memoryCategoryRepository.findUserPaths(userId));
        paths.addAll(memoryCategoryRepository.findAdminPaths());
        return paths;
    }

    /**
     * @return the model's categories by memory id, neither of them checked
     */
    private Map<String, List<String>> ask(String request) {
        MemoryCategorisation reply = memoryChatClient.prompt()
                .system(categoryPrompt)
                .user(request)
                .call()
                .entity(MemoryCategorisation.class);

        Map<String, List<String>> proposed = new LinkedHashMap<>();

        if (reply == null || reply.memories() == null) {
            return proposed;
        }

        for (CategorisedMemory memory : reply.memories()) {
            if (memory != null && memory.id() != null && memory.categories() != null) {
                proposed.computeIfAbsent(memory.id().trim(), _ -> new ArrayList<>()).addAll(memory.categories());
            }
        }

        return proposed;
    }

    /**
     * The valid paths among {@code proposed}, without repeats and without any that a deeper one
     * already implies, at most {@value #MAX_CATEGORIES}.
     */
    private static List<String> accepted(List<String> proposed) {
        List<String> paths = proposed.stream()
                .map(MemoryCategoryPath::normalize)
                .flatMap(Optional::stream)
                .distinct()
                .toList();

        return paths.stream()
                .filter(path -> paths.stream().noneMatch(other -> !other.equals(path) && MemoryCategoryPath.covers(path, other)))
                .limit(MAX_CATEGORIES)
                .toList();
    }

    private static String render(List<UncategorisedMemory> memories, Set<String> knownPaths) {
        StringBuilder rendered = new StringBuilder("Existing categories:\n");

        if (knownPaths.isEmpty()) {
            rendered.append("(none)\n");
        }

        knownPaths.forEach(path -> rendered.append("- ").append(path).append('\n'));

        rendered.append("\nMemories:\n");

        for (UncategorisedMemory memory : memories) {
            rendered.append("- id=").append(memory.id())
                    .append(" kind=").append(memory.kind())
                    .append(": ").append(PromptQuoting.quote(memory.content()))
                    .append('\n');
        }

        return rendered.toString();
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
