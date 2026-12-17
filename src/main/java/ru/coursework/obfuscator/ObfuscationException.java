package ru.coursework.obfuscator;

/** A user-facing failure with a concise explanation and preserved cause. */
public final class ObfuscationException extends Exception {
    /** Передаёт причину отказа вызывающему коду.
     * @param message текст сообщения
     */
    public ObfuscationException(String message) { super(message); }
    /** Передаёт причину отказа вызывающему коду.
     * @param message текст сообщения
     * @param cause исходная ошибка
     */
    public ObfuscationException(String message, Throwable cause) { super(message, cause); }
}

