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
    private final NameGenerator names = new NameGenerator();
    private final IdentityHashMap<Node, Rename> renames = new IdentityHashMap<>();
    private final Map<String, Rename> renamesByLocation = new HashMap<>();
    private final Map<String, Rename> renamesByLineAndName = new HashMap<>();
    private final Map<String, Rename> qualifiedMethods = new HashMap<>();
    private final Map<String, Rename> methodGroups = new HashMap<>();
    private final Map<String, Rename> sourceMethodNames = new HashMap<>();
    private final Map<String, Rename> qualifiedFields = new HashMap<>();
    private final Map<String, Rename> qualifiedTypes = new LinkedHashMap<>();
    private final Map<String, List<Rename>> simpleTypes = new HashMap<>();
    private final List<String> warnings = new ArrayList<>();

    public ObfuscationResult obfuscate(Path input, Path output) throws ObfuscationException {
        Path root = input.toAbsolutePath().normalize();
        Path target = output.toAbsolutePath().normalize();
        validate(root, target);

        List<Path> javaFiles;
        try (var paths = Files.walk(root)) {
            javaFiles = paths.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".java"))
                    .sorted().collect(Collectors.toList());
        } catch (IOException e) {
            throw new ObfuscationException("Не удалось прочитать входной каталог: " + root, e);
        }
        if (javaFiles.isEmpty()) throw new ObfuscationException("Во входном каталоге нет файлов .java: " + root);

        CombinedTypeSolver solver = new CombinedTypeSolver(new ReflectionTypeSolver(), new JavaParserTypeSolver(root));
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

        collectDeclarations(units.values());
        rewriteReferences(units.values());
        rewriteDeclarations();

        Path originals = target.resolve("original");
        Path obfuscated = target.resolve("obfuscated");
        try {
            if (Files.exists(target)) deleteTree(target);
            Files.createDirectories(originals);
            Files.createDirectories(obfuscated);
            for (Path file : javaFiles) {
                Path relative = root.relativize(file);
                copy(file, originals.resolve(relative));
                writeUnit(units.get(file), relative, obfuscated);
            }
            Path mapping = target.resolve("mapping.csv");
            writeMapping(mapping);
            if (!warnings.isEmpty()) Files.write(target.resolve("warnings.txt"), warnings, StandardCharsets.UTF_8);
            return new ObfuscationResult(originals, obfuscated, mapping, List.copyOf(warnings));
        } catch (IOException e) {
            throw new ObfuscationException("Не удалось записать результат в " + target + ": " + e.getMessage(), e);
        }
    }

    private void validate(Path root, Path output) throws ObfuscationException {
        if (!Files.isDirectory(root)) throw new ObfuscationException("Входной путь не является каталогом: " + root);
        if (output.startsWith(root)) throw new ObfuscationException("Выходной каталог не должен находиться внутри входного");
        if (root.startsWith(output)) throw new ObfuscationException("Входной каталог не должен находиться внутри выходного");
    }

    private void collectDeclarations(Collection<CompilationUnit> units) {
        for (CompilationUnit unit : units) {
            for (TypeDeclaration<?> type : unit.findAll(TypeDeclaration.class)) {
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
                simpleTypes.computeIfAbsent(old, ignored -> new ArrayList<>()).add(rename);
                if (qualified != null) qualifiedTypes.put(qualified, rename);
            }
            for (MethodDeclaration method : unit.findAll(MethodDeclaration.class)) {
                if (mustKeep(method)) continue;
                String qualified = qualifiedMethod(method);
                String group = method.findAncestor(TypeDeclaration.class)
                        .map(renames::get).filter(Objects::nonNull)
                        .map(r -> r.qualified == null ? null : r.qualified + "." + method.getNameAsString())
                        .orElseGet(() -> safe(() -> methodGroup(method.resolve())));
                Rename rename = group == null ? null : methodGroups.get(group);
                if (rename == null) {
                    Rename sameName = sourceMethodNames.get(method.getNameAsString());
                    rename = sameName != null ? sameName
                            : add(method, "METHOD", method.getNameAsString(), names::nextMethod, qualified);
                    if (sameName != null) {
                        renames.put(method, rename);
                        index(method, rename);
                        indexLineAndName(method, method.getNameAsString(), rename);
                    }
                    sourceMethodNames.putIfAbsent(method.getNameAsString(), rename);
                    if (group != null) methodGroups.put(group, rename);
                } else {
                    renames.put(method, rename);
                    index(method, rename);
                    indexLineAndName(method, method.getNameAsString(), rename);
                }
                if (qualified != null) qualifiedMethods.put(qualified, rename);
            }
            for (VariableDeclarator variable : unit.findAll(VariableDeclarator.class)) {
                boolean field = variable.getParentNode().orElse(null) instanceof FieldDeclaration;
                String qualified = field ? safe(() -> fieldKey(variable.resolve().asField())) : null;
                Rename rename = add(variable, field ? "FIELD" : "LOCAL", variable.getNameAsString(),
                        field ? names::nextField : names::nextLocal, qualified);
                if (qualified != null) qualifiedFields.put(qualified, rename);
            }
            for (Parameter parameter : unit.findAll(Parameter.class)) {
                add(parameter, "PARAMETER", parameter.getNameAsString(), names::nextLocal, null);
            }
        }
    }

    private boolean mustKeep(MethodDeclaration method) {
        if (method.getNameAsString().equals("main") && method.isPublic() && method.isStatic()) return true;
        if (method.getAnnotations().stream().anyMatch(a -> a.getNameAsString().equals("Override"))) return true;
        if (method.isNative()) return true;
        return false;
    }

    private String qualifiedMethod(MethodDeclaration method) {
        return safe(() -> method.resolve().getQualifiedSignature());
    }

    private Rename add(Node node, String kind, String old, Supplier<String> supplier, String qualified) {
        Rename rename = new Rename(kind, old, supplier.get(), qualified);
        renames.put(node, rename);
        index(node, rename);
        indexLineAndName(node, old, rename);
        return rename;
    }

    private void rewriteReferences(Collection<CompilationUnit> units) {
        List<Runnable> edits = new ArrayList<>();
        for (CompilationUnit unit : units) {
            for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
                try {
                    var resolved = call.resolve();
                    Rename rename = qualifiedMethods.get(resolved.getQualifiedSignature());
                    if (rename == null) rename = methodGroups.get(methodGroup(resolved));
                    if (rename == null && qualifiedTypes.containsKey(resolved.declaringType().getQualifiedName()))
                        rename = sourceMethodNames.get(resolved.getName());
                    if (rename == null) rename = resolved.toAst()
                            .map(n -> findByLineAndName(n, resolved.getName())).orElse(null);
                    if (rename != null) { Rename selected = rename; edits.add(() -> call.setName(selected.fresh)); }
                } catch (RuntimeException e) { warn(call, e); }
            }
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
                    List<Rename> candidates = simpleTypes.get(name.getNameAsString());
                    if (candidates != null && candidates.size() == 1) {
                        Rename selected = candidates.get(0); edits.add(() -> name.setName(selected.fresh));
                    }
                }
            }
            // Types are changed last: earlier symbol resolution depends on their original names.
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
        edits.forEach(Runnable::run);
        for (CompilationUnit unit : units) for (ImportDeclaration imp : unit.getImports()) rewriteImport(imp);
    }

    private void rewriteImport(ImportDeclaration imp) {
        String text = imp.getNameAsString();
        for (var entry : qualifiedTypes.entrySet()) {
            String oldType = entry.getKey();
            if (text.equals(oldType) || text.startsWith(oldType + ".")) {
                String packageName = oldType.contains(".") ? oldType.substring(0, oldType.lastIndexOf('.')) + "." : "";
                imp.setName(packageName + entry.getValue().fresh + text.substring(oldType.length()));
                return;
            }
        }
    }

    private void rewriteDeclarations() {
        List<Map.Entry<Node, Rename>> entries = new ArrayList<>(renames.entrySet());
        for (var entry : entries) {
            Node node = entry.getKey();
            String fresh = entry.getValue().fresh;
            if (node instanceof TypeDeclaration<?> type) {
                type.getConstructors().forEach(c -> c.setName(fresh));
                type.setName(fresh);
            } else if (node instanceof MethodDeclaration method) method.setName(fresh);
            else if (node instanceof VariableDeclarator variable) variable.setName(fresh);
            else if (node instanceof Parameter parameter) parameter.setName(fresh);
        }
    }

    private void writeUnit(CompilationUnit unit, Path originalRelative, Path obfuscatedRoot) throws IOException {
        String fileName = originalRelative.getFileName().toString();
        String base = fileName.substring(0, fileName.length() - 5);
        List<Rename> candidates = simpleTypes.get(base);
        if (candidates != null && candidates.size() == 1) fileName = candidates.get(0).fresh + ".java";
        Path parent = originalRelative.getParent();
        Path destination = (parent == null ? obfuscatedRoot : obfuscatedRoot.resolve(parent)).resolve(fileName);
        Files.createDirectories(destination.getParent());
        Files.writeString(destination, unit.toString(), StandardCharsets.UTF_8);
    }

    private void writeMapping(Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        lines.add("kind,original,obfuscated,qualified");
        renames.values().stream().distinct()
                .sorted(Comparator.comparing((Rename r) -> r.kind).thenComparing(r -> r.original))
                .forEach(r -> lines.add(csv(r.kind) + "," + csv(r.original) + "," + csv(r.fresh) + "," + csv(r.qualified)));
        Files.write(file, lines, StandardCharsets.UTF_8);
    }

    private String csv(String value) { return "\"" + (value == null ? "" : value.replace("\"", "\"\"")) + "\""; }

    private String fieldKey(com.github.javaparser.resolution.declarations.ResolvedFieldDeclaration field) {
        return field.declaringType().getQualifiedName() + "." + field.getName();
    }

    private String methodGroup(com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration method) {
        return method.declaringType().getQualifiedName() + "." + method.getName();
    }

    private Optional<Node> resolveNode(Supplier<Optional<Node>> action, Node context) {
        try { return action.get(); }
        catch (RuntimeException e) { warn(context, e); return Optional.empty(); }
    }

    private void index(Node node, Rename rename) {
        String key = locationKey(node);
        if (key != null) renamesByLocation.put(key, rename);
    }

    private void indexLineAndName(Node node, String name, Rename rename) {
        String key = lineAndNameKey(node, name);
        if (key != null) renamesByLineAndName.put(key, rename);
    }

    private Rename findByLineAndName(Node node, String name) {
        Node current = node;
        while (current != null) {
            Rename rename = renamesByLineAndName.get(lineAndNameKey(current, name));
            if (rename != null) return rename;
            if (current instanceof TypeDeclaration<?> || current instanceof MethodDeclaration) break;
            current = current.getParentNode().orElse(null);
        }
        return null;
    }

    private String lineAndNameKey(Node node, String name) {
        return node.findCompilationUnit().flatMap(CompilationUnit::getStorage)
                .flatMap(storage -> node.getBegin().map(begin ->
                        storage.getPath().toAbsolutePath().normalize() + "|" + begin.line + "|" + name))
                .orElse(null);
    }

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

    private String locationKey(Node node) {
        return node.findCompilationUnit().flatMap(CompilationUnit::getStorage)
                .flatMap(storage -> node.getRange().map(range ->
                        storage.getPath().toAbsolutePath().normalize() + "|" + range + "|" + node.getClass().getSimpleName()))
                .orElse(null);
    }

    private <T> T safe(Supplier<T> action) {
        try { return action.get(); } catch (RuntimeException e) { return null; }
    }

    private void warn(Node node, RuntimeException error) {
        String position = node.getRange().map(Object::toString).orElse("неизвестная позиция");
        warnings.add("Не разрешён символ в " + position + ": " + node + " (" + error.getClass().getSimpleName() + ")");
    }

    private void copy(Path source, Path destination) throws IOException {
        Files.createDirectories(destination.getParent());
        Files.copy(source, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
    }

    private void deleteTree(Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) Files.delete(path);
        }
    }

    private record Rename(String kind, String original, String fresh, String qualified) { }
}

