package ru.coursework.obfuscator;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.nio.file.Path;
import java.util.concurrent.Callable;

@Command(name = "java-obfuscator", mixinStandardHelpOptions = true, version = "1.0.0",
        description = "Семантически переименовывает пользовательские символы в Java 16 проекте.")
public final class Main implements Callable<Integer> {
    @Option(names = {"-i", "--input"}, required = true, paramLabel = "КАТАЛОГ",
            description = "Корневой каталог исходных .java файлов")
    private Path input;

    @Option(names = {"-o", "--output"}, required = true, paramLabel = "КАТАЛОГ",
            description = "Новый каталог результата (должен отсутствовать)")
    private Path output;

    @Override
    public Integer call() {
        try {
            ObfuscationResult result = new Obfuscator().obfuscate(input, output);
            System.out.println("Готово.");
            System.out.println("Оригиналы: " + result.originalDirectory());
            System.out.println("Результат:  " + result.obfuscatedDirectory());
            System.out.println("Таблица:    " + result.mappingFile());
            if (!result.warnings().isEmpty()) {
                System.out.println("Предупреждения: " + result.warnings().size() + " (см. warnings.txt)");
                return 2;
            }
            return 0;
        } catch (ObfuscationException e) {
            System.err.println("Ошибка: " + e.getMessage());
            return 1;
        }
    }

    public static void main(String[] args) {
        if (args.length == 0) {
            javax.swing.SwingUtilities.invokeLater(() -> new DesktopWindow().setVisible(true));
            return;
        }
        int exit = new CommandLine(new Main()).execute(args);
        System.exit(exit);
    }
}

