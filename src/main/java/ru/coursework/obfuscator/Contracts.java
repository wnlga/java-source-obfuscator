package ru.coursework.obfuscator;

import com.sun.source.util.JavacTask;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.tools.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.io.IOException;
import java.util.*;

/** Семейства переопределённых методов. */
final class Contracts {
    private final Map<String,String> parents = new HashMap<>();
    private final Set<String> fixed = new HashSet<>();

    /** Находит представителя группы переопределений и сокращает путь поиска.
     * @param key ключ метода
     * @return ключ представителя
     */
    String family(String key) {
        String parent = parents.get(key);
        if (parent == null || parent.equals(key)) return key;
        String root = family(parent);
        parents.put(key, root);
        return root;
    }

    /** Проверяет необходимость сохранить имя семейства.
     * @param key ключ метода
     * @return true для защищённого имени
     */
    boolean keep(String key) { return fixed.contains(family(key)); }

    /** Анализирует наследование и внешние контракты через javac.
     * @param files исходники
     * @return правила сохранения имён
     * @throws IOException при ошибке ввода-вывода или проверки файлов
     */
    static Contracts read(List<Path> files) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IOException("Для проверки требуется JDK 16.");
        Contracts result = new Contracts();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (var manager = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics,
                    List.of("--release","16","-proc:none","-implicit:none"), null, manager.getJavaFileObjectsFromPaths(files));
            List<TypeElement> types = new ArrayList<>();
            for (Element element : task.analyze()) if (element instanceof TypeElement type) collect(type,types);
            for (var problem : diagnostics.getDiagnostics()) if (problem.getKind()==Diagnostic.Kind.ERROR)
                throw new IOException(problem.toString());
            Set<TypeElement> local = new HashSet<>(types);
            Set<String> preserve = new HashSet<>();
            for (TypeElement type : types) {
                result.inspect(task, type, local, preserve);
            }
            preserve.forEach(key -> result.fixed.add(result.family(key)));
        }
        return result;
    }

    /** Связывает переопределения типа с методами предков.
     * @param task задача компилятора
     * @param type проверяемый тип
     * @param local типы проекта
     * @param preserve набор защищённых ключей
     */
    private void inspect(JavacTask task, TypeElement type, Set<TypeElement> local, Set<String> preserve) {
        var methods = ElementFilter.methodsIn(type.getEnclosedElements());
        for (var method : methods) {
            var mods = method.getModifiers();
            if (mods.contains(Modifier.NATIVE) || (method.getSimpleName().contentEquals("main")
                    && mods.containsAll(Set.of(Modifier.STATIC,Modifier.PUBLIC))
                    && method.getReturnType().toString().equals("void") && method.getParameters().size()==1
                    && method.getParameters().get(0).asType().toString().equals("java.lang.String[]")))
                preserve.add(key(method));
        }
        var queue = new ArrayDeque<TypeMirror>(task.getTypes().directSupertypes(type.asType()));
        Set<Element> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            TypeMirror parent = queue.remove();
            TypeElement ancestor = (TypeElement) task.getTypes().asElement(parent);
            if (!seen.add(ancestor)) continue;
            queue.addAll(task.getTypes().directSupertypes(parent));
            for (var inherited : ElementFilter.methodsIn(ancestor.getEnclosedElements()))
                for (var method : methods) if (task.getElements().overrides(method,inherited,type)) {
                    if (local.contains(ancestor)) parents.put(family(key(method)),family(key(inherited)));
                    else preserve.add(key(method));
                }
        }
    }

    /** Составляет ключ из имени владельца и метода.
     * @param m метод
     * @return сформированная строка
     */
    private static String key(ExecutableElement m) { return m.getEnclosingElement()+"."+m.getSimpleName(); }
    /** Собирает тип вместе с вложенными типами.
     * @param t текущий тип
     * @param out накопитель типов
     */
    private static void collect(TypeElement t,List<TypeElement> out) {
        out.add(t);
        ElementFilter.typesIn(t.getEnclosedElements()).forEach(n -> collect(n,out));
    }
}
