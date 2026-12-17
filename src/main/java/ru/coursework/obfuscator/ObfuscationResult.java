package ru.coursework.obfuscator;

import java.nio.file.Path;
import java.util.List;

/** Итог завершённого преобразования.
 * @param originalDirectory копии исходников
 * @param obfuscatedDirectory преобразованные файлы
 * @param mappingFile таблица имён
 * @param warnings предупреждения анализа
 */
public record ObfuscationResult(Path originalDirectory, Path obfuscatedDirectory,
                                Path mappingFile, List<String> warnings) {
    /** Сохраняет неизменяемую копию предупреждений.
     * @param originalDirectory копии исходников
     * @param obfuscatedDirectory преобразованные файлы
     * @param mappingFile таблица имён
     * @param warnings предупреждения анализа
     */
    public ObfuscationResult { warnings = List.copyOf(warnings); }
}

