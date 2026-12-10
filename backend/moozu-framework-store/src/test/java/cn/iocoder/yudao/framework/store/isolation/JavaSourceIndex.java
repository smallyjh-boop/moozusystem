package cn.iocoder.yudao.framework.store.isolation;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 轻量的 Java 源码索引（不依赖完整语法解析器）：去掉注释、把字符串字面量替换成占位符，
 * 再按括号深度切出"类型声明"和"方法声明"的范围，用于把某个位置（注解、调用）归属到 类#方法。
 *
 * 只服务于隔离规范扫描，精度够用即可：匿名类、lambda 内的代码归属到外层方法。
 */
final class JavaSourceIndex {

    enum Kind { TYPE, METHOD }

    static final class Decl {
        final Kind kind;
        final String name;
        /** 类型的全限定名（嵌套类用点连接）；方法为所属类型的全限定名 */
        final String typeFqn;
        final int headerStart;
        int bodyStart;
        int end;
        /** 声明头（已去掉注释、字面量为占位符） */
        final String header;
        final List<Annotation> annotations;

        Decl(Kind kind, String name, String typeFqn, int headerStart, String header, List<Annotation> annotations) {
            this.kind = kind;
            this.name = name;
            this.typeFqn = typeFqn;
            this.headerStart = headerStart;
            this.header = header;
            this.annotations = annotations;
        }

        boolean hasAnnotation(String simpleName) {
            return annotations.stream().anyMatch(a -> a.simpleName.equals(simpleName));
        }

        Annotation annotation(String simpleName) {
            return annotations.stream().filter(a -> a.simpleName.equals(simpleName)).findFirst().orElse(null);
        }

        String key() {
            return kind == Kind.TYPE ? typeFqn + "#*" : typeFqn + "#" + name;
        }
    }

    record Annotation(String simpleName, String args, int position) {
    }

    final Path path;
    final String packageName;
    /** 去掉注释、字面量替换为 "序号" 的代码 */
    final String code;
    final List<String> literals;
    final List<Decl> decls = new ArrayList<>();
    /** 静态导入：成员名 → 所属类的简单名（* 导入记为 类名.*） */
    final Map<String, String> staticImports = new HashMap<>();

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern STATIC_IMPORT = Pattern.compile("import\\s+static\\s+([\\w.]+)\\.(\\w+|\\*)\\s*;");
    private static final Pattern TYPE_DECL = Pattern.compile("(?:^|\\s)(class|interface|enum|record|@interface)\\s+(\\w+)");
    private static final Pattern METHOD_NAME = Pattern.compile("(\\w+)\\s*\\(");
    private static final Pattern LITERAL = Pattern.compile("\"(\\d+)\"");
    private static final Set<String> NOT_METHOD = Set.of("if", "for", "while", "switch", "catch", "synchronized",
            "return", "new", "else", "try", "do", "super", "this", "assert", "throw", "yield");

    private JavaSourceIndex(Path path, String source) {
        this.path = path;
        this.literals = new ArrayList<>();
        this.code = strip(source, literals);
        Matcher pm = PACKAGE.matcher(code);
        this.packageName = pm.find() ? pm.group(1) : "";
        Matcher sm = STATIC_IMPORT.matcher(code);
        while (sm.find()) {
            String owner = sm.group(1);
            String ownerSimple = owner.substring(owner.lastIndexOf('.') + 1);
            staticImports.put(sm.group(2).equals("*") ? ownerSimple + ".*" : sm.group(2), ownerSimple);
        }
        index();
    }

    static JavaSourceIndex parse(Path path) {
        try {
            return new JavaSourceIndex(path, Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static JavaSourceIndex parse(String fileName, String source) {
        return new JavaSourceIndex(Path.of(fileName), source);
    }

    /** backend 下所有模块的 src/main/java 源文件 */
    static List<JavaSourceIndex> scanBackend(Path backendRoot) {
        try (Stream<Path> files = Files.walk(backendRoot)) {
            return files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> p.toString().replace('\\', '/').contains("/src/main/java/"))
                    .filter(p -> !p.toString().replace('\\', '/').contains("/target/"))
                    .sorted()
                    .map(JavaSourceIndex::parse)
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ========== 查询 ==========

    /** 包含该位置的最内层声明（类型或方法） */
    Decl owner(int position) {
        Decl best = null;
        for (Decl d : decls) {
            if (d.headerStart <= position && position <= d.end) {
                if (best == null || d.headerStart >= best.headerStart) {
                    best = d;
                }
            }
        }
        return best;
    }

    /** 位置归属的 类#方法 键：类型头上的注解为 类#*，字段初始化等为 类#&lt;init&gt; */
    String ownerKey(int position) {
        Decl d = owner(position);
        if (d == null) {
            return packageName + ".<file:" + path.getFileName() + ">#*";
        }
        if (d.kind == Kind.TYPE && position >= d.bodyStart) {
            return d.typeFqn + "#<init>";
        }
        return d.key();
    }

    /** 所属的类型声明（方法所在的类，或类本身） */
    Decl enclosingType(int position) {
        Decl best = null;
        for (Decl d : decls) {
            if (d.kind == Kind.TYPE && d.headerStart <= position && position <= d.end) {
                if (best == null || d.headerStart >= best.headerStart) {
                    best = d;
                }
            }
        }
        return best;
    }

    List<Decl> types() {
        return decls.stream().filter(d -> d.kind == Kind.TYPE).toList();
    }

    /** 把一段代码里的字面量占位符还原成内容并拼接 */
    String literalText(String fragment) {
        StringBuilder sb = new StringBuilder();
        Matcher m = LITERAL.matcher(fragment);
        while (m.find()) {
            sb.append(literals.get(Integer.parseInt(m.group(1)))).append(' ');
        }
        return sb.toString();
    }

    /** 从 open（指向 '('）开始取到配对的 ')' 之间的文本 */
    String balancedArgs(int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return code.substring(open + 1, i);
                }
            }
        }
        return code.substring(open + 1);
    }

    int lineOf(int position) {
        int line = 1;
        for (int i = 0; i < position && i < code.length(); i++) {
            if (code.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    // ========== 构建索引 ==========

    private void index() {
        Deque<Object[]> stack = new ArrayDeque<>(); // [Kind 或 null（普通块）, Decl]
        int parenDepth = 0;
        int segStart = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') {
                parenDepth++;
                continue;
            }
            if (c == ')') {
                parenDepth = Math.max(0, parenDepth - 1);
                continue;
            }
            if (parenDepth > 0) {
                continue;
            }
            if (c == '{') {
                String header = code.substring(segStart, i);
                Decl parent = currentDecl(stack);
                Decl decl = classify(header, segStart, parent, stack);
                if (decl != null) {
                    decl.bodyStart = i;
                    decls.add(decl);
                }
                stack.push(new Object[]{decl});
                segStart = i + 1;
            } else if (c == ';') {
                String header = code.substring(segStart, i);
                Object[] top = stack.peek();
                if (top != null && top[0] instanceof Decl d && d.kind == Kind.TYPE) {
                    // 类型体内以分号结尾：可能是抽象方法（Mapper 接口上的 @Select 方法等）
                    Decl decl = classifyMethod(header, segStart, d);
                    if (decl != null) {
                        decl.bodyStart = i;
                        decl.end = i;
                        decls.add(decl);
                    }
                }
                segStart = i + 1;
            } else if (c == '}') {
                Object[] top = stack.poll();
                if (top != null && top[0] instanceof Decl d) {
                    d.end = i;
                }
                segStart = i + 1;
            }
        }
        // 未闭合的声明（源码异常）收尾
        for (Decl d : decls) {
            if (d.end == 0) {
                d.end = code.length();
            }
        }
    }

    private static Decl currentDecl(Deque<Object[]> stack) {
        Object[] top = stack.peek();
        return top == null ? null : (Decl) top[0];
    }

    private Decl classify(String header, int headerStart, Decl parent, Deque<Object[]> stack) {
        List<Annotation> annotations = new ArrayList<>();
        String bare = stripAnnotations(header, headerStart, annotations);
        // 只在顶层或类型体内直接识别声明；方法体内的块（if/for/匿名类）不识别
        boolean atTypeLevel = stack.isEmpty() || (parent != null && parent.kind == Kind.TYPE && isTypeBody(stack));
        if (!atTypeLevel) {
            return null;
        }
        Matcher tm = TYPE_DECL.matcher(bare);
        if (tm.find() && !bare.contains("=") && !bare.contains("new ")) {
            String name = tm.group(2);
            String fqn = parent == null ? (packageName.isEmpty() ? name : packageName + "." + name)
                    : parent.typeFqn + "." + name;
            return new Decl(Kind.TYPE, name, fqn, headerStart, header, annotations);
        }
        if (parent != null && parent.kind == Kind.TYPE) {
            return classifyMethod(header, headerStart, parent);
        }
        return null;
    }

    /** 栈顶是否为类型体（而不是方法体内的块） */
    private static boolean isTypeBody(Deque<Object[]> stack) {
        Object[] top = stack.peek();
        return top != null && top[0] instanceof Decl d && d.kind == Kind.TYPE;
    }

    private Decl classifyMethod(String header, int headerStart, Decl type) {
        List<Annotation> annotations = new ArrayList<>();
        String bare = stripAnnotations(header, headerStart, annotations);
        if (bare.contains("=") || bare.contains("->")) {
            return null;
        }
        Matcher mm = METHOD_NAME.matcher(bare);
        if (!mm.find() || NOT_METHOD.contains(mm.group(1))) {
            return null;
        }
        return new Decl(Kind.METHOD, mm.group(1), type.typeFqn, headerStart, header, annotations);
    }

    /** 去掉声明头里的注解（含括号参数），并记录注解 */
    private static String stripAnnotations(String header, int headerStart, List<Annotation> out) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < header.length()) {
            char c = header.charAt(i);
            if (c == '@' && !header.startsWith("@interface", i)) {
                int start = i;
                i++;
                while (i < header.length() && Character.isWhitespace(header.charAt(i))) {
                    i++;
                }
                int nameStart = i;
                while (i < header.length() && (Character.isJavaIdentifierPart(header.charAt(i)) || header.charAt(i) == '.')) {
                    i++;
                }
                String name = header.substring(nameStart, i);
                int j = i;
                while (j < header.length() && Character.isWhitespace(header.charAt(j))) {
                    j++;
                }
                String args = "";
                if (j < header.length() && header.charAt(j) == '(') {
                    int depth = 0;
                    int k = j;
                    for (; k < header.length(); k++) {
                        if (header.charAt(k) == '(') {
                            depth++;
                        } else if (header.charAt(k) == ')') {
                            depth--;
                            if (depth == 0) {
                                break;
                            }
                        }
                    }
                    args = header.substring(j + 1, Math.min(k, header.length()));
                    i = Math.min(k + 1, header.length());
                }
                out.add(new Annotation(name.substring(name.lastIndexOf('.') + 1), args, headerStart + start));
                sb.append(' ');
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /** 去掉注释，字符串字面量替换为 "序号"，字符字面量替换为 ' ' */
    static String strip(String src, List<String> literals) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                while (i < n && src.charAt(i) != '\n') {
                    i++;
                }
            } else if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                int end = src.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                for (int k = i; k < end; k++) {
                    if (src.charAt(k) == '\n') {
                        out.append('\n'); // 保留行号
                    }
                }
                i = end;
            } else if (src.startsWith("\"\"\"", i)) {
                int end = src.indexOf("\"\"\"", i + 3);
                end = end < 0 ? n : end;
                String content = src.substring(i + 3, end);
                out.append('"').append(literals.size()).append('"');
                literals.add(content);
                for (char ch : content.toCharArray()) {
                    if (ch == '\n') {
                        out.append('\n');
                    }
                }
                i = Math.min(n, end + 3);
            } else if (c == '"') {
                StringBuilder lit = new StringBuilder();
                i++;
                while (i < n && src.charAt(i) != '"') {
                    char ch = src.charAt(i);
                    if (ch == '\\' && i + 1 < n) {
                        char next = src.charAt(i + 1);
                        lit.append(next == 'n' ? '\n' : next == 't' ? '\t' : next);
                        i += 2;
                        continue;
                    }
                    if (ch == '\n') {
                        break; // 非法字符串，避免吞掉整个文件
                    }
                    lit.append(ch);
                    i++;
                }
                i++;
                out.append('"').append(literals.size()).append('"');
                literals.add(lit.toString());
            } else if (c == '\'') {
                i++;
                while (i < n && src.charAt(i) != '\'') {
                    if (src.charAt(i) == '\\') {
                        i++;
                    }
                    i++;
                }
                i++;
                out.append("' '");
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

}
