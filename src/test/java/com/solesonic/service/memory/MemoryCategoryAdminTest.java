package com.solesonic.service.memory;

import com.solesonic.repository.memory.MemoryCategoryRepository;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * What an administrator is refused and told. That the changes themselves move the right rows is
 * {@code MemoryCategoryRepositoryTest}'s.
 */
@ExtendWith(MockitoExtension.class)
class MemoryCategoryAdminTest {

    @Mock
    private MemoryCategoryRepository memoryCategoryRepository;

    private MemoryCategoryAdminService memoryCategoryAdminService;

    @BeforeEach
    void setUp() {
        memoryCategoryAdminService = new MemoryCategoryAdminService(memoryCategoryRepository);

        lenient().when(memoryCategoryRepository.exists("tv")).thenReturn(true);
    }

    private static void assertRefused(HttpStatus status, String message, ThrowingCallable change) {
        assertThatThrownBy(change).isInstanceOfSatisfying(ResponseStatusException.class, exception -> {
            assertThat(exception.getStatusCode()).isEqualTo(status);
            assertThat(exception.getReason()).contains(message);
        });
    }

    @Test
    void addsANormalizedPath() {
        memoryCategoryAdminService.add(" Fact.Food.Spicy things ");

        verify(memoryCategoryRepository).addAdminPath("food.spicy-things");
    }

    @ParameterizedTest
    @ValueSource(strings = {"tv", "TV", "fact.tv"})
    void refusesToAddWhatExists(String path) {
        assertRefused(HttpStatus.CONFLICT, "already exists", () -> memoryCategoryAdminService.add(path));

        verify(memoryCategoryRepository, never()).addAdminPath(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a.b.c.d.e", "tv/shows"})
    void refusesAnInvalidPath(String path) {
        assertRefused(HttpStatus.BAD_REQUEST, "1 to 4 parts", () -> memoryCategoryAdminService.add(path));
        assertRefused(HttpStatus.BAD_REQUEST, "1 to 4 parts", () -> memoryCategoryAdminService.rename("tv", path));
        assertRefused(HttpStatus.BAD_REQUEST, "1 to 4 parts", () -> memoryCategoryAdminService.merge(path, "tv"));

        verifyNoInteractions(memoryCategoryRepository);
    }

    @ParameterizedTest
    @CsvSource({"tv, TV", "tv, fact.tv", "tv, tv.favorites"})
    void refusesToMoveACategoryIntoItself(String from, String to) {
        assertRefused(HttpStatus.BAD_REQUEST, "itself", () -> memoryCategoryAdminService.rename(from, to));
        assertRefused(HttpStatus.BAD_REQUEST, "itself", () -> memoryCategoryAdminService.merge(from, to));

        verify(memoryCategoryRepository, never()).removeGroup(any());
    }

    @Test
    void suggestsMergingWhenTheNewNameIsTaken() {
        when(memoryCategoryRepository.exists("television")).thenReturn(true);

        assertRefused(HttpStatus.CONFLICT, "merge", () -> memoryCategoryAdminService.rename("television", "tv"));

        verify(memoryCategoryRepository, never()).removeGroup(any());
    }
}
