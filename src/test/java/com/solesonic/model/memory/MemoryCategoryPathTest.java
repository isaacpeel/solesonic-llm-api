package com.solesonic.model.memory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class MemoryCategoryPathTest {

    @ParameterizedTest
    @CsvSource({
            "tv, tv",
            "TV, tv",
            "' TV.Favorites ', tv.favorites",
            "tv . reality   shows, tv.reality-shows",
            "fact.tv, tv",
            "Preference.food.spicy, food.spicy",
            "instruction.a.b.c.d, a.b.c.d",
            "fact.preference.food, food",
            "fact, fact",
            "fact.fact, fact",
            "a.b.c.d, a.b.c.d"
    })
    void normalizesWhatAPersonOrTheModelWrites(String written, String stored) {
        assertThat(MemoryCategoryPath.normalize(written)).contains(stored);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", ".", "tv.", ".tv", "tv..favorites", "a.b.c.d.e", "tv_shows", "tv/shows", "tv%", "café", "fact."})
    void refusesAnythingElse(String written) {
        assertThat(MemoryCategoryPath.normalize(written)).isEmpty();
    }

    @Test
    void refusesAPathLongerThanTheColumn() {
        assertThat(MemoryCategoryPath.normalize("a".repeat(128))).isPresent();
        assertThat(MemoryCategoryPath.normalize("a".repeat(129))).isEmpty();
    }

    @Test
    void aGroupIsThePathAndWhatIsUnderIt() {
        assertThat(MemoryCategoryPath.covers("tv", "tv")).isTrue();
        assertThat(MemoryCategoryPath.covers("tv", "tv.favorites")).isTrue();
        assertThat(MemoryCategoryPath.covers("tv", "tvs")).isFalse();
        assertThat(MemoryCategoryPath.covers("tv.favorites", "tv")).isFalse();
    }

    @Test
    void movesAPathToTheMatchingPlaceUnderTheTarget() {
        assertThat(MemoryCategoryPath.move("tv", "tv", "television")).isEqualTo("television");
        assertThat(MemoryCategoryPath.move("tv.favorites", "tv", "media.television")).isEqualTo("media.television.favorites");
        assertThat(MemoryCategoryPath.move("a.a.a", "a.a", "a")).isEqualTo("a.a");
    }
}
