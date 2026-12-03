package ru.coursework.obfuscator;

import java.nio.file.Path;
import java.util.List;

/** Summary returned after a successful transformation. */
public record ObfuscationResult(Path originalDirectory, Path obfuscatedDirectory,
                                Path mappingFile, List<String> warnings) {
    public ObfuscationResult { warnings = List.copyOf(warnings); }
}

