package org.jworkflow.model;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Helpers that keep definition records deterministic. {@link WorkflowDefinition#checksum()} hashes each node's
 * {@code toString()}, so maps inside nodes must render the same way in every JVM and after a persistence round
 * trip: keys are rendered in sorted order, in the format of {@link java.util.AbstractMap#toString()}. The maps
 * themselves keep their declared order.
 */
final class CanonicalText {
    private CanonicalText() {
    }

    /**
     * Copies a map, keeping its iteration order and rejecting null keys and values as {@link Map#copyOf} does.
     * @param map map to copy, or null for an empty map
     * @param <V> the value type
     * @return an unmodifiable copy in the same order
     */
    static <V> Map<String, V> orderedCopy(Map<String, V> map) {
        if (map == null || map.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<String, V> copy = new LinkedHashMap<>();
        map.forEach((key, value) -> copy.put(Objects.requireNonNull(key, "key"), Objects.requireNonNull(value, "value")));
        return Collections.unmodifiableMap(copy);
    }

    /**
     * Renders a value with map keys sorted at every level. Lists keep their order; sets are sorted.
     * @param value value to render
     * @return the canonical text
     */
    static String of(Object value) {
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, String> sorted = new TreeMap<>();
            map.forEach((key, entry) -> sorted.put(String.valueOf(key), of(entry)));
            return sorted.entrySet().stream()
                    .map(entry -> entry.getKey() + "=" + entry.getValue())
                    .collect(Collectors.joining(", ", "{", "}"));
        }
        if (value instanceof Set<?> set) {
            return set.stream().map(CanonicalText::of).sorted().collect(Collectors.joining(", ", "[", "]"));
        }
        if (value instanceof Collection<?> collection) {
            return collection.stream().map(CanonicalText::of).collect(Collectors.joining(", ", "[", "]"));
        }
        return String.valueOf(value);
    }
}
