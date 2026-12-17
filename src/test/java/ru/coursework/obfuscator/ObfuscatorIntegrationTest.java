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

    @Test
    void internalInterfaceAndExplicitImports() throws Exception {
        Path in = temp.resolve("src");
        write(in.resolve("a/Task.java"), "package a; public interface Task { int run(); }");
        write(in.resolve("a/Tool.java"), "package a; public class Tool { public static int calc(int i){return i+1;} public static int base=4; }");
        write(in.resolve("b/App.java"), """
                package b;
                import a.Task;
                import static a.Tool.calc;
                import static a.Tool.base;
                public class App implements Task {
                    @Override public int run(){return calc(base);}
                    public static void main(String[] args){Task t=new App();System.out.print(t.run());}
                }
                """);
        var result = new Obfuscator().obfuscate(in,temp.resolve("out"));
        assertEquals(compileAndRun(in,"b.App",temp.resolve("before")),
                compileAndRun(result.obfuscatedDirectory(),"b."+mapping(result.mappingFile(),"TYPE","App"),temp.resolve("after")));
        assertFalse(mapping(result.mappingFile(),"METHOD","run").equals("run"));
    }

    @Test
    void wildcardAndSameTypeNames() throws Exception {
        Path in=temp.resolve("src");
        write(in.resolve("a/Tool.java"),"package a; public class Tool {public static int value(){return 7;}}");
        write(in.resolve("b/Tool.java"),"package b; import static a.Tool.*; public class Tool {public static void main(String[] args){System.out.print(value());}}");
        var out=new Obfuscator().obfuscate(in,temp.resolve("out"));
        String file;
        try(var stream=Files.list(out.obfuscatedDirectory().resolve("b"))){file=stream.findFirst().orElseThrow().getFileName().toString();}
        assertEquals("7",compileAndRun(out.obfuscatedDirectory(),"b."+file.replace(".java",""),temp.resolve("classes")));
    }

    @Test
    void oneFileAndReusableInstance() throws Exception {
        Path file=temp.resolve("Sample.java");
        write(file,"public class Sample {public static void main(String[] args){System.out.print(42);}}");
        var api=new Obfuscator();
        var first=api.obfuscate(file,temp.resolve("first"));
        var second=api.obfuscate(file,temp.resolve("second"));
        assertEquals(Files.readString(first.mappingFile()), Files.readString(second.mappingFile()));
        assertEquals("42",compileAndRun(second.obfuscatedDirectory(),mapping(second.mappingFile(),"TYPE","Sample"),temp.resolve("classes")));
    }

    @Test
    void commandLineErrors() throws Exception {
        String java = Path.of(System.getProperty("java.home"),"bin","java").toString();
        String jar = Path.of("build/libs/java-source-obfuscator.jar").toAbsolutePath().toString();
        assertEquals(3,new ProcessBuilder(java,"-Djava.awt.headless=true","-jar",jar).start().waitFor());
        assertEquals(3,new ProcessBuilder(java,"-jar",jar,"--unknown").start().waitFor());
        Path file=temp.resolve("Reflect.java");
        write(file,"class Reflect { Class<?> lookup(String s) throws Exception {return Class.forName(s);} }");
        assertEquals(2,new ProcessBuilder(java,"-jar",jar,"-i",file.toString(),"-o",temp.resolve("warn").toString()).start().waitFor());
        assertTrue(Files.readString(temp.resolve("warn/warnings.txt")).contains("Class.forName"));
        Path src=temp.resolve("selection");
        write(src.resolve("p/A.java"),"package p; public class A { B b; }");
        write(src.resolve("p/B.java"),"package p; public class B {}");
        write(src.resolve("Ignore.java"),"broken");
        assertEquals(0,new ProcessBuilder(java,"-jar",jar,"--root",src.toString(),"-i",src.resolve("p/A.java").toString(),"-i",src.resolve("p/B.java").toString(),"-o",temp.resolve("set").toString()).start().waitFor());
    }

    @Test
    void nestedEnumRecordAndReservedIdentifier() throws Exception {
        Path input=temp.resolve("Domain.java");
        write(input,"""
                public class Domain {
                    enum Mode { ON }
                    record Point(int x) { Point { if(x<0) throw new IllegalArgumentException(); } }
                    static class Ca {}
                    public static void main(String[] args) {
                        System.out.print(new Point(3).x() + Mode.ON.ordinal());
                    }
                }
                """);
        var result=new Obfuscator().obfuscate(input,temp.resolve("domain"));
        assertEquals("3",compileAndRun(result.obfuscatedDirectory(),mapping(result.mappingFile(),"TYPE","Domain"),temp.resolve("classes")));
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
        args.addAll(List.of("--release","16","-encoding","UTF-8","-proc:none")); args.add("-d"); args.add(classes.toString()); args.addAll(files);
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        int status = compiler.run(null, null, errors, args.toArray(String[]::new));
        assertEquals(0, status, errors.toString(StandardCharsets.UTF_8));

        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",classes.toString(),mainClass).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
        assertEquals(0,process.waitFor(),output);
        return output;
    }

    private String mapping(Path csv, String kind, String original) throws Exception {
        var field = java.util.regex.Pattern.compile("\"((?:\"\"|[^\"])*)\"(?:,|$)");
        return Files.readAllLines(csv).stream().skip(1).map(line -> field.matcher(line).results().map(m -> m.group(1).replace("\"\"", "\"")).toArray(String[]::new))
                .filter(parts -> parts[0].equals(kind) && parts[1].equals(original))
                .map(parts -> parts[2]).findFirst().orElseThrow();
    }

    private void write(Path path, String text) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, text, StandardCharsets.UTF_8);
    }

    @Test
    void reflectiveClassNameIsPreserved() throws Exception {
        Path input = temp.resolve("App.java");
        write(input, "public class App { String label() { return App.class.getSimpleName(); } }");
        var result = new Obfuscator().obfuscate(input, temp.resolve("out"));
        assertTrue(Files.exists(result.obfuscatedDirectory().resolve("App.java")));
        assertTrue(Files.readString(temp.resolve("out/warnings.txt")).contains("getSimpleName"));
    }
}
