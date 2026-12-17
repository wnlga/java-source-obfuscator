package ru.coursework.obfuscator;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseProblemException;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.resolution.declarations.ResolvedDeclaration;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Performs project-wide source obfuscation while resolving symbols against the original AST. */
public final class Obfuscator {
    private static final org.apache.logging.log4j.Logger LOG =
            org.apache.logging.log4j.LogManager.getLogger(Obfuscator.class);
    private boolean preserveTypes;
    private final NameGenerator names = new NameGenerator();
    private final IdentityHashMap<Node, Rename> renames = new IdentityHashMap<>();
    private final Map<String, Rename> renamesByLocation = new HashMap<>();
    private final Map<String, Rename> renamesByLineAndName = new HashMap<>();
    private final Map<String, Rename> qualifiedMethods = new HashMap<>();
    private final Map<String, Rename> methodGroups = new HashMap<>();
    private Contracts contracts;
    private CombinedTypeSolver solver;
    private final Map<String, Rename> qualifiedFields = new HashMap<>();
    private final Map<String, Rename> qualifiedTypes = new LinkedHashMap<>();
    private final List<String> warnings = new ArrayList<>();

    /** Запускает независимый сеанс и записывает итог в журнал.
     * @param input входной путь
     * @param output новый каталог результата
     * @return пути результата и предупреждения
     * @throws ObfuscationException если обработку нельзя завершить
     */
    public ObfuscationResult obfuscate(Path input, Path output) throws ObfuscationException {
        LOG.info("Обработка {} → {}", input, output);
        try {
            var result = new Obfuscator().transform(input, output);
            result.warnings().forEach(message -> LOG.warn("{}", message));
            LOG.info("Готово. Предупреждений: {}", result.warnings().size());
            return result;
        } catch (ObfuscationException e) {
            LOG.error("Отказ: {}", e.getMessage());
            throw e;
        } catch (RuntimeException e) {
            LOG.error("Сбой анализа", e);
            throw new ObfuscationException("Ошибка анализа " + input + ": " + e.getMessage(), e);
        }
    }

    /** Координирует разбор, переименование и публикацию.
     * @param input входной путь
     * @param output новый каталог результата
     * @return пути результата и предупреждения
     * @throws ObfuscationException если обработку нельзя завершить
     */
    private ObfuscationResult transform(Path input, Path output) throws ObfuscationException {
        Path selected = input.toAbsolutePath().normalize();
        boolean single = Files.isRegularFile(selected) && selected.toString().endsWith(".java");
        Path root = single ? selected.getParent() : selected;
        Path target = output.toAbsolutePath().normalize();
        validate(single ? selected : root, target);

        List<Path> javaFiles = discover(selected);
        var units = parse(root, javaFiles);
        try { contracts = Contracts.read(javaFiles); }
        catch (IOException e) { throw new ObfuscationException("Проверка исходников: " + e.getMessage(), e); }
        units.values().forEach(u -> u.findAll(SimpleName.class).forEach(n -> names.reserve(n.asString())));
        checkNames(units.values());
        collectDeclarations(units.values());
        rewriteReferences(units.values());
        rewriteDeclarations();

        return publish(root, target, units);
    }

    /** Находит исходники Java в стабильном порядке.
     * @param root корень исходников
     * @return отсортированный список путей
     * @throws ObfuscationException если обработку нельзя завершить
     */
    private List<Path> discover(Path root) throws ObfuscationException {
        List<Path> javaFiles;
        try (var paths = Files.walk(root)) {
            javaFiles = paths.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .sorted().collect(Collectors.toList());
        } catch (IOException e) {
            throw new ObfuscationException("Не удалось прочитать входной каталог: " + root, e);
        }
        if (javaFiles.isEmpty()) throw new ObfuscationException("Во входном каталоге нет файлов .java: " + root);

        return javaFiles;
    }

    /** Разбирает исходники с общим контекстом разрешения имён.
     * @param root корень исходников
     * @param javaFiles список файлов
     * @return деревья по путям файлов
     * @throws ObfuscationException если обработку нельзя завершить
     */
    private Map<Path, CompilationUnit> parse(Path root, List<Path> javaFiles) throws ObfuscationException {
        solver = new CombinedTypeSolver(new ReflectionTypeSolver(), new JavaParserTypeSolver(root));
        ParserConfiguration config = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_16)
                .setCharacterEncoding(StandardCharsets.UTF_8)
                .setSymbolResolver(new JavaSymbolSolver(solver));
        JavaParser parser = new JavaParser(config);
        Map<Path, CompilationUnit> units = new LinkedHashMap<>();
        for (Path file : javaFiles) {
            try {
                var parsed = parser.parse(file);
                if (!parsed.isSuccessful() || parsed.getResult().isEmpty()) {
                    throw new ObfuscationException("Синтаксическая ошибка в " + file + ": " + parsed.getProblems());
                }
                units.put(file, parsed.getResult().orElseThrow());
            } catch (IOException | ParseProblemException e) {
                throw new ObfuscationException("Не удалось разобрать файл " + file + ": " + e.getMessage(), e);
            }
        }

        return units;
    }

    /** Запрещает замену имён типов при чтении имени класса.
     * @param units деревья исходников
     */
    private void checkNames(Collection<CompilationUnit> units) {
        var sensitive = Set.of("getSimpleName", "getName", "getCanonicalName", "getTypeName", "forName");
        for (var unit : units) {
            for (var call : unit.findAll(MethodCallExpr.class)) {
                if (!sensitive.contains(call.getNameAsString())) continue;
                var owner = safe(() -> call.resolve().declaringType().getQualifiedName());
                if ("java.lang.Class".equals(owner) || owner == null) {
                    preserveTypes = true;
                    warnings.add(call + ": сохранены имена типов проекта из-за обращения к имени класса.");
                }
            }
        }
    }

    /** Проверяет сборку во временной папке и переносит готовый результат.
     * @param root корень исходников
     * @param target каталог назначения
     * @param units деревья исходников
     * @return пути результата и предупреждения
     * @throws ObfuscationException если обработку нельзя завершить
     */
    private ObfuscationResult publish(Path root, Path target, Map<Path, CompilationUnit> units)
            throws ObfuscationException {
        Path stage;
        try { stage = Files.createTempDirectory(target.getParent(), ".obfuscator-"); }
        catch (IOException e) { throw new ObfuscationException("Не удалось создать временную папку: " + e.getMessage(), e); }
        Path originals = stage.resolve("original");
        Path obfuscated = stage.resolve("obfuscated");
        try {
            Files.createDirectories(originals);
            Files.createDirectories(obfuscated);
            for (Path file : units.keySet()) {
                Path relative = root.relativize(file);
                copy(file, originals.resolve(relative));
                writeUnit(units.get(file), relative, obfuscated);
            }
            Path mapping = stage.resolve("mapping.csv");
            writeMapping(mapping);
            if (!warnings.isEmpty()) Files.write(stage.resolve("warnings.txt"), warnings, StandardCharsets.UTF_8);
            Workspace.compile(obfuscated, stage.resolve(".classes"));
            Files.move(stage, target);
            return new ObfuscationResult(target.resolve("original"), target.resolve("obfuscated"), target.resolve("mapping.csv"), warnings);
        } catch (IOException e) {
            throw new ObfuscationException("Не удалось записать результат в " + target + ": " + e.getMessage(), e);
        } finally {
            if (Files.exists(stage)) try (var paths = Files.walk(stage)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            } catch (IOException cleanup) { stage.toFile().deleteOnExit(); }
        }
    }

    /** Исключает пересечение входа с выходом и перезапись.
     * @param root корень исходников
     * @param output новый каталог результата
     * @throws ObfuscationException если обработку нельзя завершить
     */
    private void validate(Path root, Path output) throws ObfuscationException {
        if (!Files.isDirectory(root) && !(Files.isRegularFile(root) && root.toString().endsWith(".java"))) throw new ObfuscationException("Входной путь не является каталогом: " + root);
        if (Files.exists(output, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new ObfuscationException("Путь результата уже существует: " + output);
        if (output.startsWith(root)) throw new ObfuscationException("Выходной каталог не должен находиться внутри входного");
        if (root.startsWith(output)) throw new ObfuscationException("Входной каталог не должен находиться внутри выходного");
    }

    /** Строит план замен до изменения дерева.
     * @param units деревья исходников
     */
    private void collectDeclarations(Collection<CompilationUnit> units) {
        for (CompilationUnit unit : units) {
            if (!preserveTypes) collectTypes(unit);
            collectMethods(unit);
            collectVariables(unit);
        }
    }

    /** Регистрирует имена объявленных типов.
     * @param unit дерево файла
     */
    private void collectTypes(CompilationUnit unit) {
        for (TypeDeclaration<?> type : unit.stream().filter(TypeDeclaration.class::isInstance).map(n -> (TypeDeclaration<?>) n).toList()) {
            if (type instanceof AnnotationDeclaration) continue;
            String old = type.getNameAsString();
            String fresh = names.nextType();
            String qualified = safe(() -> {
                if (type instanceof ClassOrInterfaceDeclaration c) return c.resolve().getQualifiedName();
                if (type instanceof EnumDeclaration e) return e.resolve().getQualifiedName();
                if (type instanceof RecordDeclaration r) return r.resolve().getQualifiedName();
                return null;
            });
            Rename rename = new Rename("TYPE", old, fresh, qualified);
            renames.put(type, rename);
            index(type, rename);
            if (qualified != null) qualifiedTypes.put(qualified, rename);
        }
    }

    /** Закрепляет одно имя за семейством методов.
     * @param unit дерево файла
     */
    private void collectMethods(CompilationUnit unit) {
        for (MethodDeclaration method : unit.findAll(MethodDeclaration.class)) {
            var declaration = method.resolve();
            String group = methodGroup(declaration);
            if (contracts.keep(group)) continue;
            String qualified = declaration.getQualifiedSignature();
            String family = contracts.family(group);
            Rename previous = methodGroups.get(family);
            String fresh = previous == null ? names.nextMethod() : previous.fresh;
            Rename rename = add(method, "METHOD", method.getNameAsString(), () -> fresh, qualified);
            methodGroups.put(family, rename);
            methodGroups.put(group, rename);
            if (qualified != null) qualifiedMethods.put(qualified, rename);
        }
    }

    /** Различает поля, локальные переменные и параметры.
     * @param unit дерево файла
     */
    private void collectVariables(CompilationUnit unit) {
        for (VariableDeclarator variable : unit.findAll(VariableDeclarator.class)) {
            boolean field = variable.getParentNode().orElse(null) instanceof FieldDeclaration;
            String qualified = field ? safe(() -> fieldKey(variable.resolve().asField())) : null;
            Rename rename = add(variable, field ? "FIELD" : "LOCAL", variable.getNameAsString(),
                    field ? names::nextField : names::nextLocal, qualified);
            if (qualified != null) qualifiedFields.put(qualified, rename);
        }
        for (Parameter parameter : unit.findAll(Parameter.class)) {
            if (parameter.getParentNode().orElse(null) instanceof RecordDeclaration) continue;
            add(parameter, "PARAMETER", parameter.getNameAsString(), names::nextLocal, null);
        }
    }

    /** Создаёт замену и индексирует её по позиции объявления.
     * @param node узел дерева
     * @param kind категория объявления
     * @param old прежнее имя
     * @param supplier генератор имени
     * @param qualified полное имя
     * @return запись замены
     */
    private Rename add(Node node, String kind, String old, Supplier<String> supplier, String qualified) {
        Rename rename = new Rename(kind, old, supplier.get(), qualified);
        renames.put(node, rename);
        index(node, rename);
        indexLineAndName(node, old, rename);
        return rename;
    }

    /** Применяет отложенные изменения после разрешения ссылок.
     * @param units деревья исходников
     */
    private void rewriteReferences(Collection<CompilationUnit> units) {
        List<Runnable> edits = new ArrayList<>();
        for (CompilationUnit unit : units) {
            rewriteCalls(unit, edits);
            rewriteMembers(unit, edits);
            rewriteNames(unit, edits);
            rewriteTypes(unit, edits);
        }
        edits.forEach(Runnable::run);
        for (CompilationUnit unit : units) for (ImportDeclaration imp : unit.getImports()) rewriteImport(imp);
    }

    /** Планирует замену вызовов и отмечает рефлексию.
     * @param unit дерево файла
     * @param edits отложенные замены
     */
    private void rewriteCalls(CompilationUnit unit, List<Runnable> edits) {
        for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
            try {
                var resolved = call.resolve();
                if (resolved.declaringType().getQualifiedName().equals("java.lang.Class") && Set.of("getMethod","getField","getDeclaredMethod","getDeclaredField").contains(resolved.getName())) warn(call,new IllegalArgumentException("Проверьте строковый аргумент рефлексии"));
                Rename rename = qualifiedMethods.get(resolved.getQualifiedSignature());
                if (rename == null) rename = methodGroups.get(methodGroup(resolved));
                if (rename != null) { Rename selected = rename; edits.add(() -> call.setName(selected.fresh)); }
            } catch (RuntimeException e) { warn(call, e); }
        }
    }

    /** Находит ссылки на методы и обращения к полям.
     * @param unit дерево файла
     * @param edits отложенные замены
     */
    private void rewriteMembers(CompilationUnit unit, List<Runnable> edits) {
        for (MethodReferenceExpr ref : unit.findAll(MethodReferenceExpr.class)) {
            resolveNode(() -> ref.resolve().toAst(), ref).map(this::findRename)
                    .ifPresent(r -> edits.add(() -> ref.setIdentifier(r.fresh)));
        }
        for (FieldAccessExpr field : unit.findAll(FieldAccessExpr.class)) {
            try {
                var resolved = field.resolve();
                Rename rename = resolved.isField() ? qualifiedFields.get(fieldKey(resolved.asField()))
                        : resolved.toAst().map(n -> findByLineAndName(n, resolved.getName())).orElse(null);
                if (rename != null) { Rename selected = rename; edits.add(() -> field.setName(selected.fresh)); }
            } catch (RuntimeException e) { warn(field, e); }
        }
    }

    /** Сопоставляет простые имена с переменными и типами.
     * @param unit дерево файла
     * @param edits отложенные замены
     */
    private void rewriteNames(CompilationUnit unit, List<Runnable> edits) {
        for (NameExpr name : unit.findAll(NameExpr.class)) {
            boolean resolvedDeclaration = false;
            Rename rename = null;
            try {
                var resolved = name.resolve();
                resolvedDeclaration = true;
                rename = resolved.isField() ? qualifiedFields.get(fieldKey(resolved.asField()))
                        : resolved.toAst().map(n -> findByLineAndName(n, resolved.getName())).orElse(null);
            } catch (RuntimeException e) { /* It can be a type used as an expression scope. */ }
            if (rename != null) { Rename selected = rename; edits.add(() -> name.setName(selected.fresh)); }
            else if (!resolvedDeclaration) {
                try {
                    var symbol = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
                            .getContext(name, solver).solveType(name.getNameAsString());
                    if (symbol.isSolved()) {
                        Rename type = qualifiedTypes.get(symbol.getCorrespondingDeclaration().getQualifiedName());
                        if (type != null) edits.add(() -> name.setName(type.fresh));
                    } else warn(name, new IllegalArgumentException("Неизвестный символ"));
                } catch (RuntimeException error) { warn(name,error); }
            }
        }
        // Types are changed last: earlier symbol resolution depends on their original names.
    }

    /** Разрешает упоминания типов до изменения дерева.
     * @param unit дерево файла
     * @param edits отложенные замены
     */
    private void rewriteTypes(CompilationUnit unit, List<Runnable> edits) {
        for (ClassOrInterfaceType type : unit.findAll(ClassOrInterfaceType.class)) {
            try {
                ResolvedReferenceType resolved = type.resolve().asReferenceType();
                Rename rename = qualifiedTypes.get(resolved.getQualifiedName());
                if (rename == null) rename = resolved.getTypeDeclaration().flatMap(ResolvedDeclaration::toAst)
                        .map(this::findRename).orElse(null);
                if (rename != null) { Rename selected = rename; edits.add(() -> type.setName(selected.fresh)); }
            } catch (RuntimeException e) { warn(type, e); }
        }
    }

    /** Меняет путь импорта с учётом плана замен.
     * @param imp узел импорта
     */
    private void rewriteImport(ImportDeclaration imp) {
        String text = imp.getNameAsString();
        for (var entry : qualifiedTypes.entrySet().stream().sorted(Map.Entry.<String,Rename>comparingByKey(Comparator.comparingInt(String::length).reversed())).toList()) {
            String oldType = entry.getKey();
            if (text.equals(oldType) || text.startsWith(oldType + ".")) {
                String packageName = oldType.contains(".") ? oldType.substring(0, oldType.lastIndexOf('.')) + "." : "";
                String suffix = text.substring(oldType.length());
                if (imp.isStatic() && !imp.isAsterisk() && !suffix.isEmpty()) {
                    Rename member = qualifiedFields.get(text);
                    if (member == null) member = methodGroups.get(text);
                    if (member != null) suffix = "." + member.fresh;
                }
                imp.setName(packageName + entry.getValue().fresh + suffix);
                return;
            }
        }
    }

    /** Обновляет объявления и имена конструкторов. */
    private void rewriteDeclarations() {
        List<Map.Entry<Node, Rename>> entries = new ArrayList<>(renames.entrySet());
        for (var entry : entries) {
            Node node = entry.getKey();
            String fresh = entry.getValue().fresh;
            if (node instanceof TypeDeclaration<?> type) {
                type.getConstructors().forEach(c -> c.setName(fresh));
                if (type instanceof RecordDeclaration record) record.getCompactConstructors().forEach(c -> c.setName(fresh));
                type.setName(fresh);
            } else if (node instanceof MethodDeclaration method) method.setName(fresh);
            else if (node instanceof VariableDeclarator variable) variable.setName(fresh);
            else if (node instanceof Parameter parameter) parameter.setName(fresh);
        }
    }

    /** Сохраняет единицу компиляции под именем выходного файла.
     * @param unit дерево файла
     * @param originalRelative относительный путь
     * @param obfuscatedRoot каталог преобразованных файлов
     * @throws IOException при ошибке ввода-вывода или проверки файлов
     */
    private void writeUnit(CompilationUnit unit, Path originalRelative, Path obfuscatedRoot) throws IOException {
        String fileName = originalRelative.getFileName().toString();
        String base = fileName.substring(0, fileName.length() - 5);
        for (var type : unit.getTypes()) {
            Rename symbol = renames.get(type);
            if (symbol != null && symbol.original.equals(base)) fileName = symbol.fresh + ".java";
        }
        Path parent = originalRelative.getParent();
        Path destination = (parent == null ? obfuscatedRoot : obfuscatedRoot.resolve(parent)).resolve(fileName);
        Files.createDirectories(destination.getParent());
        Files.writeString(destination, unit.toString(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
    }

    /** Записывает соответствия имён в CSV.
     * @param file путь таблицы
     * @throws IOException при ошибке ввода-вывода или проверки файлов
     */
    private void writeMapping(Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("kind,original,obfuscated,qualified");
        renames.values().stream()
                .sorted(Comparator.comparing((Rename r) -> r.kind).thenComparing(r -> r.original).thenComparing(r -> Objects.toString(r.qualified,"")).thenComparing(r -> r.fresh))
                .forEach(r -> lines.add(csv(r.kind) + "," + csv(r.original) + "," + csv(r.fresh) + "," + csv(r.qualified)));
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    /** Экранирует кавычки в ячейке CSV.
     * @param value значение для кодирования
     * @return сформированная строка
     */
    private String csv(String value) { return "\"" + (value == null ? "" : value.replace("\"", "\"\"")) + "\""; }

    /** Формирует ключ поля с учётом владельца.
     * @param field поле
     * @return сформированная строка
     */
    private String fieldKey(com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration field) {
        return field.declaringType().getQualifiedName() + "." + field.getName();
    }

    /** Определяет общий ключ перегруженных методов.
     * @param method метод
     * @return сформированная строка
     */
    private String methodGroup(com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration method) {
        return method.declaringType().getQualifiedName() + "." + method.getName();
    }

    /** Получает исходный узел либо регистрирует предупреждение.
     * @param action операция разрешения
     * @param context место обращения
     * @return найденный узел либо пустой контейнер
     */
    private Optional<Node> resolveNode(Supplier<Optional<Node>> action, Node context) {
        try { return action.get(); }
        catch (RuntimeException e) { warn(context, e); return Optional.empty(); }
    }

    /** Индексирует объявление по диапазону исходного текста.
     * @param node узел дерева
     * @param rename запись замены
     */
    private void index(Node node, Rename rename) {
        String key = locationKey(node);
        if (key != null) renamesByLocation.put(key, rename);
    }

    /** Индексирует объявление по строке и имени.
     * @param node узел дерева
     * @param name идентификатор
     * @param rename запись замены
     */
    private void indexLineAndName(Node node, String name, Rename rename) {
        String key = lineAndNameKey(node, name);
        if (key != null) renamesByLineAndName.put(key, rename);
    }

    /** Ищет замену по строке и имени.
     * @param node узел дерева
     * @param name идентификатор
     * @return замена либо null
     */
    private Rename findByLineAndName(Node node, String name) {
        if (node instanceof VariableDeclarationExpr || node instanceof FieldDeclaration) {
            for (VariableDeclarator v : node.findAll(VariableDeclarator.class))
                if (v.getNameAsString().equals(name)) return renamesByLocation.get(locationKey(v));
        }
        return renamesByLineAndName.get(lineAndNameKey(node, name));
    }

    /** Объединяет путь, строку и имя для поиска.
     * @param node узел дерева
     * @param name идентификатор
     * @return сформированная строка
     */
    private String lineAndNameKey(Node node, String name) {
        return node.findCompilationUnit().flatMap(CompilationUnit::getStorage)
                .flatMap(storage -> node.getBegin().map(begin ->
                        storage.getPath().toAbsolutePath().normalize() + "|" + begin.line + ":" + begin.column + "|" + name))
                .orElse(null);
    }

    /** Ищет замену узла или ближайшего объявления.
     * @param node узел дерева
     * @return замена либо null
     */
    private Rename findRename(Node node) {
        Node current = node;
        while (current != null) {
            Rename direct = renames.get(current);
            if (direct != null) return direct;
            Rename located = renamesByLocation.get(locationKey(current));
            if (located != null) return located;
            if (current instanceof TypeDeclaration<?> || current instanceof MethodDeclaration) break;
            current = current.getParentNode().orElse(null);
        }
        return null;
    }

    /** Кодирует путь, диапазон и вид узла.
     * @param node узел дерева
     * @return сформированная строка
     */
    private String locationKey(Node node) {
        return node.findCompilationUnit().flatMap(CompilationUnit::getStorage)
                .flatMap(storage -> node.getRange().map(range ->
                        storage.getPath().toAbsolutePath().normalize() + "|" + range + "|" + node.getClass().getSimpleName()))
                .orElse(null);
    }

    /** Допускает отсутствие необязательных сведений о символе.
     * @param <T> тип результата
     * @param action операция разрешения
     * @return значение или null при ошибке
     */
    private <T> T safe(Supplier<T> action) {
        try { return action.get(); } catch (RuntimeException e) { return null; }
    }

    /** Добавляет предупреждение с местом ошибки.
     * @param node узел дерева
     * @param error причина сбоя
     */
    private void warn(Node node, RuntimeException error) {
        String position = node.findCompilationUnit().flatMap(CompilationUnit::getStorage).map(s -> s.getPath().toString()).orElse("?") + " " + node.getRange().map(Object::toString).orElse("неизвестная позиция");
        warnings.add("Не разрешён символ в " + position + ": " + node + " (" + Objects.toString(error.getMessage(), error.getClass().getSimpleName()) + ")");
    }

    /** Создаёт родительские папки и копирует исходник.
     * @param source путь исходников
     * @param destination путь копии
     * @throws IOException при ошибке ввода-вывода или проверки файлов
     */
    private void copy(Path source, Path destination) throws IOException {
        Files.createDirectories(destination.getParent());
        Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
    }

    /** Запись плана замены идентификатора. */
    private record Rename(String kind, String original, String fresh, String qualified) { }
}
