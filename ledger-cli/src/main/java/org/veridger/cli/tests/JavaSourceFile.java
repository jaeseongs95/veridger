// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.cli.tests.JavaTokens.Kind;
import org.veridger.cli.tests.JavaTokens.Token;

/**
 * What a Java source file declares, read from its text alone: the types, their superclasses, their methods and the annotations of
 * both, each with its place in the text, so that a command can also change what is written there. Nothing is compiled or run.
 * {@link JavaTestFinder} puts the files of a scan together and tells which of the methods are tests.
 *
 * <p>The classes inside a method are left out, as no test framework runs them.
 */
final class JavaSourceFile {

    /** A part of the source, from {@code start} to before {@code end}. */
    record Span(int start, int end) {
    }

    /** An import with the name after {@code import} (or {@code import static}); one of a whole package or type ends with {@code .*}. */
    record Import(String name, boolean isStatic, Span span) {
    }

    /**
     * One value of an annotation as it is written, and the text it stands for: a literal, a string constant of the same file, or
     * several of them joined with {@code +}. It is null for everything else, which only a compiler can tell.
     */
    record Value(String written, @Nullable String text) {
    }

    /** An annotation, with its name as it is written (simple or qualified) and the values of each of its attributes. */
    record Annotation(String name, Map<String, List<Value>> values, Span span) {

        String simpleName() {
            return name.substring(name.lastIndexOf('.') + 1);
        }

        /** The values of {@code attribute}; none when it is not written. */
        List<Value> valuesOf(String attribute) {
            return values.getOrDefault(attribute, List.of());
        }
    }

    /**
     * A method. Its signature is its name and the simple names of its parameter types without type arguments, as JUnit names it:
     * {@code prices(List, int[])}. The declaration starts with the first annotation or modifier. A method without a body is
     * abstract, whether it says so or not.
     */
    record Method(String signature, Set<String> modifiers, boolean hasBody, List<Annotation> annotations, Span declaration) {

        @Nullable Annotation annotation(String simpleName) {
            return find(annotations, simpleName);
        }
    }

    /** A class, an interface, an enum, a record or an annotation type. */
    static final class Type {

        private final JavaSourceFile file;
        private final @Nullable Type outer;
        private final Type top;
        private final String keyword;
        private final String simpleName;
        private final Set<String> modifiers;
        private final List<Annotation> annotations;
        private final Map<String, String> typeVariables;
        private final @Nullable String superclass;
        private final List<String> interfaces;
        private final int start;
        private final Map<String, Method> methods = new LinkedHashMap<>();

        private Type(JavaSourceFile file, @Nullable Type outer, Head head, Header header) {
            this.file = file;
            this.outer = outer;
            this.top = outer == null ? this : outer.top;
            this.keyword = header.keyword;
            this.simpleName = header.name;
            this.modifiers = head.modifiers;
            this.annotations = head.annotations;
            this.typeVariables = header.typeVariables;
            boolean isInterface = isInterface();
            this.superclass = isInterface || header.extended.isEmpty() ? null : header.extended.getFirst();
            this.interfaces = isInterface ? header.extended : header.implemented;
            this.start = head.start;
        }

        JavaSourceFile file() {
            return file;
        }

        @Nullable Type outer() {
            return outer;
        }

        /** The top-level type that this one stands in, or the type itself. */
        Type top() {
            return top;
        }

        String simpleName() {
            return simpleName;
        }

        /** The name with {@code .} between all its parts, as other sources write it. */
        String canonicalName() {
            return nameWith(".");
        }

        /** The name with {@code $} before a nested type, as the class file has it. */
        String binaryName() {
            return nameWith("$");
        }

        /**
         * The package and the names of the types around this one. It is put together when it is asked for: kept in each type, the
         * names of types that nest n deep would take the memory of n times n characters.
         */
        private String nameWith(String separator) {
            Deque<String> names = new ArrayDeque<>();
            for (Type type = this; type != null; type = type.outer) {
                names.push(type.simpleName);
            }
            return (file.packageName.isEmpty() ? "" : file.packageName + ".") + String.join(separator, names);
        }

        /** The superclass as the source names it, or null. */
        @Nullable String superclass() {
            return superclass;
        }

        /** The interfaces that this type implements or, as an interface, extends, as the source names them. */
        List<String> interfaces() {
            return interfaces;
        }

        List<Annotation> annotations() {
            return annotations;
        }

        @Nullable Annotation annotation(String name) {
            return find(annotations, name);
        }

        List<Method> methods() {
            return List.copyOf(methods.values());
        }

        boolean declares(String signature) {
            return methods.containsKey(signature);
        }

        boolean isPrivate() {
            return modifiers.contains("private");
        }

        /** Where the declaration starts: at its first annotation or modifier. */
        int start() {
            return start;
        }

        private boolean isInterface() {
            return "interface".equals(keyword) || ANNOTATION_TYPE.equals(keyword);
        }

        /** Whether an object of this very type can be made, so that a test framework may run it. */
        boolean isConcrete() {
            return "record".equals(keyword) || "class".equals(keyword) && !modifiers.contains("abstract");
        }

        /** Whether an object of this type belongs to one of the type around it. */
        boolean isInner() {
            return outer != null && "class".equals(keyword) && !modifiers.contains("static") && !outer.isInterface();
        }

        /** The type that a type variable stands for once the source is compiled, or the name itself when it is none. */
        private String erased(String name, Map<String, String> ofMethod) {
            Set<String> seen = new HashSet<>();
            String current = name;
            while (seen.add(current)) {
                String bound = ofMethod.get(current);
                for (Type scope = this; bound == null && scope != null; scope = scope.isInner() ? scope.outer : null) {
                    bound = scope.typeVariables.get(current);
                }
                if (bound == null) {
                    return current;
                }
                current = bound;
            }
            return current;
        }
    }

    /** What stands before the keyword of a type or before the type of a method. */
    private record Head(int start, List<Annotation> annotations, Set<String> modifiers, int next) {
    }

    /** What a type declares before its body, whose opening brace is at {@code body}. */
    private record Header(String keyword, String name, Map<String, String> typeVariables, List<String> extended,
            List<String> implemented, int body) {
    }

    /** Something read from the tokens, and the index of the token after it. */
    private record Parsed<T>(T value, int next) {
    }

    private static final String ANNOTATION_TYPE = "@interface";
    private static final Set<String> TYPE_KEYWORDS = Set.of("class", "interface", "enum");
    private static final Set<String> MODIFIERS = Set.of("public", "protected", "private", "static", "final", "abstract",
            "default", "synchronized", "native", "transient", "volatile", "strictfp", "sealed");

    private final String path;
    private final String source;
    private final JavaTokens tokens;
    private final Set<String> typeNames;
    private final Map<String, String> constants;
    private final List<Import> imports = new ArrayList<>();
    private final List<Type> types = new ArrayList<>();
    private String packageName = "";
    private int packageEnd;

    private JavaSourceFile(String path, String source) {
        this.path = path;
        this.source = source;
        this.tokens = new JavaTokens(source);
        this.typeNames = namesOfTypes();
        this.constants = stringConstants();
        readDeclarations();
    }

    /** Reads {@code source}, the text of the file {@code path}; a place in it counts from its start, a byte order mark included. */
    static JavaSourceFile parse(String source, String path) {
        return new JavaSourceFile(path, source);
    }

    String path() {
        return path;
    }

    String packageName() {
        return packageName;
    }

    /** Where the package statement ends, or 0 when there is none. */
    int packageEnd() {
        return packageEnd;
    }

    /** The names of the imports that are not static. */
    List<String> imports() {
        return imports.stream().filter(statement -> !statement.isStatic()).map(Import::name).toList();
    }

    /** Every import in its order. */
    List<Import> importStatements() {
        return List.copyOf(imports);
    }

    /** The types in the order they start in the source. */
    List<Type> types() {
        return List.copyOf(types);
    }

    private static @Nullable Annotation find(List<Annotation> annotations, String simpleName) {
        for (Annotation annotation : annotations) {
            if (Objects.equals(annotation.simpleName(), simpleName)) {
                return annotation;
            }
        }
        return null;
    }

    /** Reads one declaration after the other; the types whose bodies are open are on a stack, however deep they nest. */
    private void readDeclarations() {
        Deque<Type> open = new ArrayDeque<>();
        int at = 0;
        while (at < tokens.size()) {
            if (tokens.isSign(at, "}")) {
                open.poll();
                at++;
                continue;
            }
            Head head = head(at);
            int next = head.next;
            Header header = header(next);
            if (header != null) {
                Type type = new Type(this, open.peek(), head, header);
                types.add(type);
                open.push(type);
                at = "enum".equals(header.keyword) ? endOfStatement(header.body + 1) : header.body + 1;
            } else if (open.isEmpty() && tokens.isName(next, "package")) {
                Parsed<String> name = nameUntilSemicolon(next + 1);
                packageName = name.value;
                packageEnd = endOf(name.next);
                at = name.next;
            } else if (open.isEmpty() && tokens.isName(next, "import")) {
                boolean isStatic = tokens.isName(next + 1, "static");
                Parsed<String> name = nameUntilSemicolon(isStatic ? next + 2 : next + 1);
                imports.add(new Import(name.value, isStatic, new Span(tokens.get(next).start(), endOf(name.next))));
                at = name.next;
            } else {
                at = readMember(open.peek(), head);
            }
        }
    }

    /** Where the token before the one at {@code next} ends. */
    private int endOf(int next) {
        return tokens.get(Math.min(next, tokens.size()) - 1).end();
    }

    private Parsed<String> nameUntilSemicolon(int start) {
        StringBuilder name = new StringBuilder();
        int at = start;
        while (at < tokens.size() && !tokens.isSign(at, ";")) {
            name.append(tokens.get(at++).text());
        }
        return new Parsed<>(name.toString(), at + 1);
    }

    private Head head(int start) {
        List<Annotation> annotations = new ArrayList<>();
        Set<String> modifiers = new HashSet<>();
        int at = start;
        while (at < tokens.size()) {
            if (isAnnotation(at)) {
                Parsed<Annotation> annotation = annotation(at);
                annotations.add(annotation.value);
                at = annotation.next;
            } else if (tokens.isName(at) && MODIFIERS.contains(tokens.get(at).text())) {
                modifiers.add(tokens.get(at++).text());
            } else if (tokens.isName(at, "non") && tokens.isSign(at + 1, "-")) {
                at += 3;
            } else {
                break;
            }
        }
        return new Head(start < tokens.size() ? tokens.get(start).start() : source.length(), List.copyOf(annotations),
                Set.copyOf(modifiers), at);
    }

    private boolean isAnnotation(int at) {
        return tokens.isSign(at, "@") && tokens.isName(at + 1) && !tokens.isName(at + 1, "interface");
    }

    /** The header of the type whose keyword is at {@code at}, or null when no type with a body starts there. */
    private @Nullable Header header(int at) {
        String keyword;
        int name = at + 1;
        if (tokens.isSign(at, "@") && tokens.isName(at + 1, "interface")) {
            keyword = ANNOTATION_TYPE;
            name++;
        } else if (tokens.isName(at) && (TYPE_KEYWORDS.contains(tokens.get(at).text())
                || tokens.isName(at, "record") && (tokens.isSign(at + 2, "(") || tokens.isSign(at + 2, "<")))) {
            keyword = tokens.get(at).text();
        } else {
            return null;
        }
        if (!tokens.isName(name)) {
            return null;
        }
        Parsed<Map<String, String>> variables = typeVariables(name + 1);
        int next = tokens.isSign(variables.next, "(") ? tokens.closerOf(variables.next) + 1 : variables.next;
        List<String> extended = new ArrayList<>();
        List<String> implemented = new ArrayList<>();
        while (tokens.isName(next)) {
            Parsed<List<String>> names = typeNames(next + 1);
            if (tokens.isName(next, "extends")) {
                extended.addAll(names.value);
            } else if (tokens.isName(next, "implements")) {
                implemented.addAll(names.value);
            }
            next = names.next;
        }
        return tokens.isSign(next, "{")
                ? new Header(keyword, tokens.get(name).text(), variables.value, extended, implemented, next) : null;
    }

    /** The names of types separated by {@code ,}, without their type arguments and annotations. */
    private Parsed<List<String>> typeNames(int start) {
        List<String> names = new ArrayList<>();
        StringBuilder name = new StringBuilder();
        int at = start;
        while (at < tokens.size()) {
            if (isAnnotation(at)) {
                at = annotation(at).next;
            } else if (tokens.isSign(at, "<")) {
                at = afterTypeArguments(at);
            } else if (tokens.isSign(at, ".")) {
                name.append('.');
                at++;
            } else if (tokens.isName(at) && (name.isEmpty() || name.charAt(name.length() - 1) == '.')) {
                name.append(tokens.get(at++).text());
            } else if (tokens.isSign(at, ",")) {
                names.add(name.toString());
                name.setLength(0);
                at++;
            } else {
                break;
            }
        }
        if (!name.isEmpty()) {
            names.add(name.toString());
        }
        return new Parsed<>(names, at);
    }

    /** The type variables declared at {@code at}, each with the simple name of what it becomes when the source is compiled. */
    private Parsed<Map<String, String>> typeVariables(int at) {
        if (!tokens.isSign(at, "<")) {
            return new Parsed<>(Map.of(), at);
        }
        Map<String, String> variables = new HashMap<>();
        int end = afterTypeArguments(at);
        int next = at + 1;
        while (next < end) {
            if (isAnnotation(next)) {
                next = annotation(next).next;
                continue;
            }
            if (tokens.isName(next)) {
                String variable = tokens.get(next).text();
                Parsed<List<String>> bound = tokens.isName(next + 1, "extends") ? typeNames(next + 2)
                        : new Parsed<>(List.of("Object"), next + 1);
                String name = bound.value.isEmpty() ? "Object" : bound.value.getFirst();
                variables.put(variable, name.substring(name.lastIndexOf('.') + 1));
            }
            next = afterComma(next, end);
        }
        return new Parsed<>(variables, end);
    }

    /** The index after the next {@code ,} that stands in no brackets, or {@code end}. */
    private int afterComma(int start, int end) {
        int at = start;
        while (at < end && !tokens.isSign(at, ",")) {
            at = tokens.isSign(at, "<") ? afterTypeArguments(at) : afterToken(at);
        }
        return Math.min(at + 1, end);
    }

    /** The index after the token at {@code at}, or after the bracket that closes it. */
    private int afterToken(int at) {
        boolean opens = tokens.isSign(at, "(") || tokens.isSign(at, "{") || tokens.isSign(at, "[");
        return opens ? tokens.closerOf(at) + 1 : at + 1;
    }

    /** The index after the {@code >} that closes the {@code <} at {@code open}; a list left open ends with its statement. */
    private int afterTypeArguments(int open) {
        int depth = 0;
        int at = open;
        while (at < tokens.size() && !tokens.isSign(at, ";") && !tokens.isSign(at, "{") && !tokens.isSign(at, "}")) {
            if (tokens.isSign(at, "<")) {
                depth++;
            } else if (tokens.isSign(at, ">") && --depth == 0) {
                return at + 1;
            }
            at = afterToken(at);
        }
        return at;
    }

    /** The index after the {@code ;} that ends the statement, or the one of the brace that closes the type before it. */
    private int endOfStatement(int start) {
        int at = start;
        while (at < tokens.size() && !tokens.isSign(at, "}")) {
            if (tokens.isSign(at, ";")) {
                return at + 1;
            }
            at = afterToken(at);
        }
        return at;
    }

    /** Reads the member of {@code type} after its {@code head}, keeps it when it is a method, and answers what follows it. */
    private int readMember(@Nullable Type type, Head head) {
        Parsed<Map<String, String>> variables = typeVariables(head.next);
        int first = variables.next;
        int at = first;
        while (at < tokens.size()) {
            if (tokens.isSign(at, "(") && at > first && tokens.isName(at - 1)) {
                return readMethod(type, head, variables.value, first, at);
            }
            if (tokens.isSign(at, "=") || tokens.isSign(at, ";")) {
                return endOfStatement(at);
            }
            if (tokens.isSign(at, "{")) {
                return tokens.closerOf(at) + 1;
            }
            if (tokens.isSign(at, "}")) {
                return at;
            }
            at = isAnnotation(at) ? annotation(at).next : tokens.isSign(at, "<") ? afterTypeArguments(at) : afterToken(at);
        }
        return at;
    }

    private int readMethod(@Nullable Type type, Head head, Map<String, String> variables, int first, int open) {
        int close = tokens.closerOf(open);
        int end = close + 1;
        while (end < tokens.size() && !tokens.isSign(end, "{") && !tokens.isSign(end, ";") && !tokens.isSign(end, "}")) {
            end = afterToken(end);
        }
        if (end >= tokens.size()) {
            return end;
        }
        int next = tokens.isSign(end, "}") ? end : afterToken(end);
        boolean hasReturnType = open - 1 > first;
        if (type != null && hasReturnType) {
            List<String> parameters = new ArrayList<>();
            int at = open + 1;
            while (at < close) {
                int after = afterComma(at, close);
                String parameter = parameterType(type, variables, at, tokens.isSign(after - 1, ",") ? after - 1 : after);
                if (parameter != null) {
                    parameters.add(parameter);
                }
                at = after;
            }
            String signature = tokens.get(open - 1).text() + "(" + String.join(", ", parameters) + ")";
            Span declaration = new Span(head.start, tokens.get(Math.min(next, tokens.size()) - 1).end());
            type.methods.putIfAbsent(signature,
                    new Method(signature, head.modifiers, tokens.isSign(end, "{"), head.annotations, declaration));
        }
        return next;
    }

    /** The simple name of the type of the parameter that stands from {@code start} to {@code end}; null when there is none. */
    private @Nullable String parameterType(Type type, Map<String, String> variables, int start, int end) {
        List<String> names = new ArrayList<>();
        int dimensions = 0;
        boolean qualified = false;
        int at = start;
        while (at < end) {
            if (isAnnotation(at)) {
                at = annotation(at).next;
                continue;
            }
            if (tokens.isSign(at, "<")) {
                at = afterTypeArguments(at);
                continue;
            }
            if (tokens.isName(at) && !tokens.isName(at, "final")) {
                names.add(tokens.get(at).text());
            } else if (tokens.isSign(at, "[") || tokens.isSign(at, "...")) {
                dimensions++;
            }
            qualified |= tokens.isSign(at, ".");
            at++;
        }
        if (names.size() < 2 || "this".equals(names.getLast())) {
            return null;
        }
        String written = names.get(names.size() - 2);
        return (qualified ? written : type.erased(written, variables)) + "[]".repeat(dimensions);
    }

    private Parsed<Annotation> annotation(int at) {
        StringBuilder name = new StringBuilder(tokens.get(at + 1).text());
        int next = at + 2;
        while (tokens.isSign(next, ".") && tokens.isName(next + 1)) {
            name.append('.').append(tokens.get(next + 1).text());
            next += 2;
        }
        Map<String, List<Value>> values = new LinkedHashMap<>();
        if (tokens.isSign(next, "(")) {
            int close = tokens.closerOf(next);
            int argument = next + 1;
            while (argument < close) {
                int end = endOfValue(argument, close);
                boolean named = tokens.isName(argument) && tokens.isSign(argument + 1, "=") && !tokens.isSign(argument + 2, "=");
                values.put(named ? tokens.get(argument).text() : "value", values(named ? argument + 2 : argument, end));
                argument = end + 1;
            }
            next = close + 1;
        }
        int last = Math.min(next, tokens.size()) - 1;
        return new Parsed<>(new Annotation(name.toString(), values, new Span(tokens.get(at).start(), tokens.get(last).end())),
                next);
    }

    /** The index of the {@code ,} that ends the value at {@code start}, or {@code end}. */
    private int endOfValue(int start, int end) {
        int at = start;
        while (at < end && !tokens.isSign(at, ",")) {
            at = afterToken(at);
        }
        return Math.min(at, end);
    }

    /** The value from {@code start} to {@code end}, or the values of the array that stands there. */
    private List<Value> values(int start, int end) {
        if (!tokens.isSign(start, "{")) {
            return start < end ? List.of(value(start, end)) : List.of();
        }
        List<Value> items = new ArrayList<>();
        int close = Math.min(tokens.closerOf(start), end);
        int item = start + 1;
        while (item < close) {
            int itemEnd = endOfValue(item, close);
            if (itemEnd > item) {
                items.add(value(item, itemEnd));
            }
            item = itemEnd + 1;
        }
        return items;
    }

    private Value value(int start, int end) {
        return new Value(source.substring(tokens.get(start).start(), tokens.get(end - 1).end()), text(start, end, constants));
    }

    /** The text of string literals and string constants of the file joined with {@code +}; null when a piece is anything else. */
    private @Nullable String text(int start, int end, Map<String, String> known) {
        StringBuilder text = new StringBuilder();
        int at = start;
        while (at < end) {
            Token token = tokens.get(at++);
            String piece = null;
            if (token.kind() == Kind.TEXT) {
                piece = token.text();
            } else if (token.kind() == Kind.NAME) {
                // a constant may have the name of its type before it; the one of a type of another file is not known
                boolean ofThisFile = true;
                while (at + 1 < end && tokens.isSign(at, ".") && tokens.isName(at + 1)) {
                    ofThisFile = typeNames.contains(token.text());
                    token = tokens.get(at + 1);
                    at += 2;
                }
                piece = ofThisFile ? known.get(token.text()) : null;
            }
            if (piece == null) {
                return null;
            }
            text.append(piece);
            if (at == end) {
                return text.toString();
            }
            if (!tokens.isSign(at++, "+")) {
                return null;
            }
        }
        return null;
    }

    /** The simple names of the types that the file declares. */
    private Set<String> namesOfTypes() {
        Set<String> names = new HashSet<>();
        for (int i = 0; i < tokens.size(); i++) {
            boolean keyword = tokens.isName(i) && TYPE_KEYWORDS.contains(tokens.get(i).text()) || tokens.isName(i, "record");
            if (keyword && tokens.isName(i + 1)) {
                names.add(tokens.get(i + 1).text());
            }
        }
        return names;
    }

    /**
     * The {@code static final String} constants of the file by simple name. One whose name is declared twice (in two types) is
     * left out, as which of them an annotation means is not known without compiling.
     */
    private Map<String, String> stringConstants() {
        Map<String, Span> declared = new LinkedHashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (int i = 0; i < tokens.size(); i++) {
            if (tokens.isName(i, "String") && tokens.isName(i + 1) && tokens.isSign(i + 2, "=") && isConstant(i)) {
                String name = tokens.get(i + 1).text();
                int end = i + 3;
                while (end < tokens.size() && !tokens.isSign(end, ";")) {
                    end++;
                }
                if (declared.put(name, new Span(i + 3, end)) != null) {
                    ambiguous.add(name);
                }
            }
        }
        declared.keySet().removeAll(ambiguous);
        Map<String, String> values = new HashMap<>();
        // a constant may use one that is declared after it, so the ones left are tried again while any was found
        int known;
        do {
            known = values.size();
            declared.forEach((name, value) -> {
                String text = values.containsKey(name) ? null : text(value.start(), value.end(), values);
                if (text != null) {
                    values.put(name, text);
                }
            });
        } while (values.size() > known);
        return values;
    }

    /** Whether the modifiers right before the type at {@code type} make its field a constant. */
    private boolean isConstant(int type) {
        boolean isStatic = false;
        boolean isFinal = false;
        for (int i = type - 1; tokens.isName(i) && MODIFIERS.contains(tokens.get(i).text()); i--) {
            isStatic |= tokens.isName(i, "static");
            isFinal |= tokens.isName(i, "final");
        }
        return isStatic && isFinal;
    }
}
