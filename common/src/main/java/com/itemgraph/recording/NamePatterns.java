package com.itemgraph.recording;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Matches lower-case names against exact names and patterns in which {@code *} stands for any text. */
final class NamePatterns {
    private final Set<String> names = new HashSet<>();
    private final List<Pattern> patterns = new ArrayList<>();

    NamePatterns(Collection<String> entries) {
        for (String entry : entries) {
            String name = entry.toLowerCase(Locale.ROOT);
            if (name.indexOf('*') < 0) {
                names.add(name);
            } else {
                patterns.add(Pattern.compile(java.util.Arrays.stream(name.split("\\*", -1)).map(Pattern::quote)
                        .collect(Collectors.joining(".*")), Pattern.DOTALL));
            }
        }
    }

    boolean isEmpty() {
        return names.isEmpty() && patterns.isEmpty();
    }

    boolean matches(String name) {
        if (name == null || isEmpty()) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return names.contains(lower) || patterns.stream().anyMatch(pattern -> pattern.matcher(lower).matches());
    }
}
