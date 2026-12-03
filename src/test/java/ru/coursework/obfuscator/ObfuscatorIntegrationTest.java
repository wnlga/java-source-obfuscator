package ru.coursework.obfuscator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class ObfuscatorIntegrationTest {
    @TempDir Path temp;
    @Test
    void existingDestinationSurvives() throws Exception {
        Path input = temp.resolve("src");
        write(input.resolve("Demo.java"), "class Demo {}");
        Path target = temp.resolve("output");
        write(target.resolve("keep.txt"), "keep");
        assertThrows(ObfuscationException.class, () -> new Obfuscator().obfuscate(input, target));
        assertEquals("keep", Files.readString(target.resolve("keep.txt")));
    }

    @Test
    void multiFileProgramCompilesAndKeepsBehavior() throws Exception {
        Path input = temp.resolve("input");
        write(input.resolve("demo/Calculator.java"), """
                package demo;
                public class Calculator {
                    private int offset;
                    public Calculator(int offset) { this.offset = offset; }
                    public int add(int left, int right) {
                        int result = left + right + offset;
                        return result;
                    }
                }
                """);
        write(input.resolve("demo/App.java"), """
                package demo;
                public class App {
                    public static void main(String[] args) {
                        Calculator calculator = new Calculator(3);
                        System.out.println(calculator.add(4, 5));
                    }
                }
                """);

        String before = compileAndRun(input, "demo.App", temp.resolve("classes-before"));
        ObfuscationResult result = new Obfuscator().obfuscate(input, temp.resolve("result"));
        assertTrue(Files.exists(result.originalDirectory().resolve("demo/App.java")));
        assertTrue(Files.exists(result.mappingFile()));

        String appClass = mapping(result.mappingFile(), "TYPE", "App");
        String after = compileAndRun(result.obfuscatedDirectory(), "demo." + appClass,
                temp.resolve("classes-after"));
        assertEquals(before, after);
        assertEquals("12" + System.lineSeparator(), after);
    }

    @Test
    void preservesMainAndOverrideContract() throws Exception {
        Path input = temp.resolve("contract-input");
        write(input.resolve("sample/Runner.java"), """
                package sample;
                public class Runner implements Runnable {
                    public static void main(String[] args) { new Runner().run(); }
                    @Override public void run() { System.out.println("contract-ok"); }
                }
                """);
        ObfuscationResult result = new Obfuscator().obfuscate(input, temp.resolve("contract-result"));
        String renamed = mapping(result.mappingFile(), "TYPE", "Runner");
        String output = compileAndRun(result.obfuscatedDirectory(), "sample." + renamed,
                temp.resolve("contract-classes"));
        assertEquals("contract-ok" + System.lineSeparator(), output);
        String transformed = Files.readString(result.obfuscatedDirectory().resolve("sample/" + renamed + ".java"));
        assertTrue(transformed.contains("void main("));
        assertTrue(transformed.contains("void run("));
    }

    @Test
    void reportsMissingInputAndProtectsNestedOutput() {
        ObfuscationException missing = assertThrows(ObfuscationException.class,
                () -> new Obfuscator().obfuscate(temp.resolve("missing"), temp.resolve("out")));
        assertTrue(missing.getMessage().contains("не является каталогом"));
        Path input = temp.resolve("nested-input");
        assertDoesNotThrow(() -> Files.createDirectories(input));
        ObfuscationException nested = assertThrows(ObfuscationException.class,
                () -> new Obfuscator().obfuscate(input, input.resolve("out")));
        assertTrue(nested.getMessage().contains("не должен находиться внутри"));
    }

    private String compileAndRun(Path sourceRoot, String mainClass, Path classes) throws Exception {
        Files.createDirectories(classes);
        List<String> files;
        try (var stream = Files.walk(sourceRoot)) {
            files = stream.filter(p -> p.toString().endsWith(".java"))
                    .map(Path::toString).collect(Collectors.toList());
        }
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "Tests require a JDK, not a JRE");
        var args = new java.util.ArrayList<String>();
        args.add("-d"); args.add(classes.toString()); args.addAll(files);
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int status = compiler.run(null, null, errors, args.toArray(String[]::new));
        assertEquals(0, status, errors.toString(StandardCharsets.UTF_8));

        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try (PrintStream replacement = new PrintStream(captured, true, StandardCharsets.UTF_8)) {
            System.setOut(replacement);
            try (var loader = new java.net.URLClassLoader(new java.net.URL[]{classes.toUri().toURL()})) {
                loader.loadClass(mainClass).getMethod("main", String[].class).invoke(null, (Object) new String[0]);
            }
        } finally { System.setOut(original); }
        return captured.toString(StandardCharsets.UTF_8);
    }

    private String mapping(Path csv, String kind, String original) throws Exception {
        return Files.readAllLines(csv).stream().skip(1).map(line -> line.replace("\"", "").split(",", -1))
                .filter(parts -> parts[0].equals(kind) && parts[1].equals(original))
                .map(parts -> parts[2]).findFirst().orElseThrow();
    }

    private void write(Path path, String text) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, text, StandardCharsets.UTF_8);
    }
}

