package ru.coursework.obfuscator;

import java.util.HashSet;
import java.util.Set;

/** Generates deterministic, valid and intentionally meaningless Java identifiers. */
final class NameGenerator {
    private final Set<String> occupied = new HashSet<>();
    private final int[] counters = new int[4];
    /** Исключает исходный идентификатор из выдачи.
     * @param name идентификатор
     */
    void reserve(String name) { occupied.add(name); }
    /** Выдаёт свободное имя типа.
     * @return сформированная строка
     */
    String nextType() { return next("C", 0); }
    /** Выдаёт свободное имя метода.
     * @return сформированная строка
     */
    String nextMethod() { return next("m", 1); }
    /** Выдаёт свободное имя поля.
     * @return сформированная строка
     */
    String nextField() { return next("f", 2); }
    /** Выдаёт свободное имя параметра или переменной.
     * @return сформированная строка
     */
    String nextLocal() { return next("v", 3); }
    /** Продвигает счётчик до первого свободного имени.
     * @param prefix начало имени
     * @param category индекс счётчика
     * @return сформированная строка
     */
    private String next(String prefix, int category) {
        String candidate;
        do { candidate = prefix + encode(counters[category]++); } while (!occupied.add(candidate));
        return candidate;
    }

    /** Кодирует номер буквами для суффикса имени.
     * @param value значение для кодирования
     * @return сформированная строка
     */
    private String encode(int value) {
        StringBuilder result = new StringBuilder();
        do {
            result.append((char) ('a' + value % 26));
            value = value / 26 - 1;
        } while (value >= 0);
        return result.reverse().toString();
    }
}

