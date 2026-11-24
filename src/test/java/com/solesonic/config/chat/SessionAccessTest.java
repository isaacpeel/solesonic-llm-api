package com.solesonic.config.chat;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Only the model reads its session. The session holds tool output (mail, Jira issues, web pages), so
 * if an endpoint, chat search, memory reflection or interest discovery read it, tool output could
 * reach a user's screen or become evidence of what the user said. Every class that names the session
 * API or its tables is listed here, so adding a new reader means changing this test and justifying it.
 */
class SessionAccessTest {

    private static final Path MAIN_SOURCES = Path.of("src", "main", "java");

    private static final Pattern SESSION_ACCESS = Pattern.compile("org\\.springframework\\.ai\\.session|ai_session");

    private static final Set<String> ALLOWED = Set.of(
            "com/solesonic/config/chat/ModelExchangeLoggingAdvisor.java",
            "com/solesonic/config/chat/SessionCompaction.java",
            "com/solesonic/config/chat/SessionEventCorrelationAdvisor.java",
            "com/solesonic/config/chat/SessionMemoryConfig.java",
            "com/solesonic/repository/user/UserLifecycleRepository.java",
            "com/solesonic/service/chat/ConversationSessionCleanup.java",
            "com/solesonic/service/chat/ConversationSessionService.java",
            "com/solesonic/service/prompt/PromptService.java",
            "com/solesonic/service/prompt/SlashCommandRouter.java",
            "com/solesonic/service/prompt/ToolCallService.java");

    private static final List<String> NEVER_READERS = List.of(
            "com/solesonic/api/",
            "com/solesonic/service/memory/",
            "com/solesonic/service/interest/",
            "com/solesonic/service/push/");

    @Test
    void onlyTheModelMemoryClassesTouchTheSession() {
        assertThat(sessionReaders()).isSubsetOf(ALLOWED);
    }

    @Test
    void noEndpointMemoryInterestOrPushCodeTouchesTheSession() {
        assertThat(sessionReaders())
                .noneMatch(path -> NEVER_READERS.stream().anyMatch(path::startsWith));
    }

    private static List<String> sessionReaders() {
        assertThat(MAIN_SOURCES).isDirectory();

        try (Stream<Path> paths = Files.walk(MAIN_SOURCES)) {
            return paths
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(SessionAccessTest::touchesTheSession)
                    .map(path -> MAIN_SOURCES.relativize(path).toString().replace('\\', '/'))
                    .toList();
        } catch (IOException ioException) {
            throw new UncheckedIOException(ioException);
        }
    }

    private static boolean touchesTheSession(Path path) {
        try {
            return SESSION_ACCESS.matcher(Files.readString(path)).find();
        } catch (IOException ioException) {
            throw new UncheckedIOException(ioException);
        }
    }
}
