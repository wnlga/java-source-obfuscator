package ru.coursework.obfuscator;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import javax.tools.ToolProvider;

/** Выборочная обработка и компиляция. */
final class Workspace {
    /** Собирает выбранные файлы в отдельном рабочем каталоге.
     * @param inputs выбранные файлы
     * @param root корень исходников
     * @param output новый каталог результата
     * @return пути результата и предупреждения
     * @throws IOException при ошибке ввода-вывода или проверки файлов
     * @throws ObfuscationException если обработку нельзя завершить
     */
    static ObfuscationResult selected(List<Path> inputs, Path root, Path output) throws IOException, ObfuscationException {
        Path base = root.toRealPath();
        Path target = output.toAbsolutePath().normalize();
        if (target.startsWith(base) || base.startsWith(target))
            throw new IOException("Результат должен находиться отдельно от корня исходников");
        Path stage = Files.createTempDirectory("java-selection-");
        try {
            for (Path file : inputs) {
                Path real = file.toRealPath();
                if (!real.startsWith(base) || !Files.isRegularFile(real) || !real.toString().endsWith(".java"))
                    throw new IOException("Ожидается .java внутри исходного корня: " + file);
                Path copy = stage.resolve(base.relativize(real));
                Files.createDirectories(copy.getParent());
                Files.copy(real, copy);
            }
            return new Obfuscator().obfuscate(stage, target);
        } finally { remove(stage); }
    }

    /** Проверяет выходные файлы компилятором JDK.
     * @param source путь исходников
     * @param classes папка классов
     * @throws IOException при ошибке ввода-вывода или проверки файлов
     */
    static void compile(Path source, Path classes) throws IOException {
        Files.createDirectory(classes);
        List<String> options = new ArrayList<>(List.of("--release","16","-encoding","UTF-8","-proc:none","-classpath",
                classes.toString(),"-d",classes.toString()));
        try (var files = Files.walk(source)) {
            files.filter(f -> f.toString().endsWith(".java")).map(Path::toString).forEach(options::add);
        }
        var errors = new java.io.ByteArrayOutputStream();
        int status = ToolProvider.getSystemJavaCompiler().run(null,null,errors,options.toArray(String[]::new));
        if (status != 0) throw new IOException(errors.toString(java.nio.charset.Charset.defaultCharset()));
        remove(classes);
    }

    /** Удаляет временные файлы от листьев к корню.
     * @param path временный путь
     * @throws IOException при ошибке ввода-вывода или проверки файлов
     */
    static void remove(Path path) throws IOException {
        if (Files.notExists(path)) return;
        try (var stream = Files.walk(path)) {
            for (Path entry : stream.sorted(Comparator.reverseOrder()).toList()) Files.delete(entry);
        }
    }
}
