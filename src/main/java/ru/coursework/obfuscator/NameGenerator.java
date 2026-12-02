package ru.coursework.obfuscator;

import java.util.concurrent.atomic.AtomicInteger;

/** Generates deterministic, valid and intentionally meaningless Java identifiers. */
final class NameGenerator {
    private final AtomicInteger type = new AtomicInteger();
    private final AtomicInteger method = new AtomicInteger();
    private final AtomicInteger field = new AtomicInteger();
    private final AtomicInteger local = new AtomicInteger();

    String nextType() { return "C" + encode(type.getAndIncrement()); }
    String nextMethod() { return "m" + encode(method.getAndIncrement()); }
    String nextField() { return "f" + encode(field.getAndIncrement()); }
    String nextLocal() { return "v" + encode(local.getAndIncrement()); }

    private String encode(int value) {
        StringBuilder result = new StringBuilder();
        do {
            result.append((char) ('a' + value % 26));
            value = value / 26 - 1;
        } while (value >= 0);
        return result.reverse().toString();
    }
}

