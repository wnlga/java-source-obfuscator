package ru.coursework.obfuscator;

import java.util.HashSet;
import java.util.Set;

/** Generates deterministic, valid and intentionally meaningless Java identifiers. */
final class NameGenerator {
    private final Set<String> occupied = new HashSet<>();
    private final int[] counters = new int[4];
    void reserve(String name) { occupied.add(name); }
    String nextType() { return next("C", 0); }
    String nextMethod() { return next("m", 1); }
    String nextField() { return next("f", 2); }
    String nextLocal() { return next("v", 3); }
    private String next(String prefix, int category) {
        String candidate;
        do { candidate = prefix + encode(counters[category]++); } while (!occupied.add(candidate));
        return candidate;
    }

    private String encode(int value) {
        StringBuilder result = new StringBuilder();
        do {
            result.append((char) ('a' + value % 26));
            value = value / 26 - 1;
        } while (value >= 0);
        return result.reverse().toString();
    }
}

