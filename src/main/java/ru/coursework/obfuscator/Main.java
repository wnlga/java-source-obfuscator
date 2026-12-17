package ru.coursework.obfuscator;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.concurrent.Callable;

/** Точка входа CLI и JavaFX. */
@Command(name = "java-obfuscator", mixinStandardHelpOptions = true, version = "1.0.0",
        description = "Семантически переименовывает пользовательские символы в Java 16 проекте.")
public final class Main implements Callable<Integer> {
    @Option(names = {"-i", "--input"}, required = true, paramLabel = "КАТАЛОГ",
            description = "Файл .java или каталог исходников")
    private java.util.List<Path> input;

    @Option(names = "--root", description = "Общий корень для нескольких файлов")
    private Path root;

    @Option(names = {"-o", "--output"}, required = true, paramLabel = "КАТАЛОГ",
            description = "Новый каталог результата (должен отсутствовать)")
    private Path output;

    /** Обрабатывает параметры командной строки и запускает преобразование.
     * @return код завершения от 0 до 3
     */
    @Override
    public Integer call() {
        try {
            if (input.size() > 1 && root == null) { System.err.println("Укажите общий корень --root"); return 3; }
            ObfuscationResult result = root == null ? new Obfuscator().obfuscate(input.get(0), output)
                    : Workspace.selected(input, root, output);
            System.out.println(result.warnings().isEmpty() ? "Готово." : "Требуется проверка.");
            System.out.println("Оригиналы: " + result.originalDirectory());
            System.out.println("Результат:  " + result.obfuscatedDirectory());
            System.out.println("Таблица:    " + result.mappingFile());
            if (!result.warnings().isEmpty()) {
                System.out.println("Предупреждения: " + result.warnings().size() + " (см. warnings.txt)");
                return 2;
            }
            return 0;
        } catch (ObfuscationException | java.io.IOException e) {
            System.err.println("Ошибка: " + e.getMessage());
            return 1;
        }
    }

    /** Выбирает режим по наличию аргументов.
     * @param args аргументы командной строки
     */
    public static void main(String[] args) {
        if (args.length == 0) {
            if (java.awt.GraphicsEnvironment.isHeadless()) { new CommandLine(new Main()).usage(System.err); System.exit(3); }
            javafx.application.Application.launch(DesktopWindow.class, args);
            return;
        }
        int exit = new CommandLine(new Main()).setParameterExceptionHandler((ex, argv) -> { System.err.println(ex.getMessage()); return 3; }).execute(args);
        System.exit(exit);
    }
}

