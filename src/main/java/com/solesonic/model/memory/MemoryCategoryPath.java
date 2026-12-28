package com.solesonic.model.memory;

import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The rules for a category path such as {@code tv.favorites}, stored without the memory's kind. A
 * <em>group</em> is a path and everything under it: {@code tv} covers {@code tv.favorites} but not
 * {@code tvs}.
 */
public final class MemoryCategoryPath {
    public static final String RULE = "A category must have 1 to 4 parts of letters, digits and hyphens, "
            + "separated by dots, and be 128 characters or fewer";

    private static final int MAX_CHARACTERS = 128;
    private static final int MAX_PARTS = 4;
    private static final String SEPARATOR = ".";
    private static final Pattern PART = Pattern.compile("[a-z0-9-]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Set<String> KINDS = Arrays.stream(MemoryKind.values())
            .map(kind -> kind.name().toLowerCase(Locale.ROOT))
            .collect(Collectors.toUnmodifiableSet());

    private MemoryCategoryPath() {
    }

    /**
     * The path as stored: lower case, spaces inside a part made hyphens, any leading kinds removed,
     * so that a stored path always normalizes to itself.
     *
     * @return empty when what is left is not a valid path
     */
    public static Optional<String> normalize(String path) {
        List<String> parts = Arrays.stream(StringUtils.defaultString(path).toLowerCase(Locale.ROOT).split("\\.", -1))
                .map(part -> WHITESPACE.matcher(part.trim()).replaceAll("-"))
                .toList();

        while (parts.size() > 1 && KINDS.contains(parts.getFirst())) {
            parts = parts.subList(1, parts.size());
        }

        return Optional.of(String.join(SEPARATOR, parts)).filter(MemoryCategoryPath::isValid);
    }

    private static boolean isValid(String path) {
        String[] parts = path.split("\\.", -1);

        return parts.length <= MAX_PARTS
                && path.length() <= MAX_CHARACTERS
                && Arrays.stream(parts).allMatch(part -> PART.matcher(part).matches());
    }

    public static boolean covers(String group, String path) {
        return path.equals(group) || path.startsWith(group + SEPARATOR);
    }

    /**
     * Where {@code path}, which {@code from} covers, belongs once {@code from} has become {@code to}.
     */
    public static String move(String path, String from, String to) {
        return to + path.substring(from.length());
    }
}
