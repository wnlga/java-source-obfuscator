package ru.coursework.obfuscator;

/** A user-facing failure with a concise explanation and preserved cause. */
public final class ObfuscationException extends Exception {
    public ObfuscationException(String message) { super(message); }
    public ObfuscationException(String message, Throwable cause) { super(message, cause); }
}

