package com.devhub.batch.api.dyn;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Biên dịch mã nguồn Java từ chuỗi trong bộ nhớ qua javax.tools.JavaCompiler
 * (ToolProvider) — không ghi file .java/.class ra đĩa.
 *
 *  - Input: map filePath → content (đường dẫn kiểu com/example/DemoBatch.java).
 *  - Output: các .class (binary name → bytes) + map class → file nguồn sinh ra
 *    nó (dùng để lưu COMPILED_CLASSES theo từng FILE_PATH).
 *  - Diagnostics trả về theo (file, line, column, message) cho editor hiển thị.
 *
 * JVM target khớp build hệ thống (maven.compiler.release=21) để class biên
 * dịch tại đây có thể chạy ở mọi node worker cùng baseline Java 21.
 * Annotation processing bị tắt (-proc:none) — không cho phép mã người dùng
 * chạy codegen trong lúc biên dịch.
 */
public final class DynamicCompiler {

    private DynamicCompiler() {}

    /** Một lỗi/cảnh báo biên dịch theo vị trí trong file nguồn. */
    public record CompileDiagnostic(
            String filePath, long line, long column, String message, boolean isError, String code) {}

    /** Kết quả compile: ok = không có ERROR; classes = binaryName → bytes. */
    public record CompileOutput(
            boolean ok,
            Map<String, byte[]> classes,
            Map<String, String> classToSource,
            List<CompileDiagnostic> diagnostics) {}

    private static final String RELEASE_TARGET = "21";

    /** In-memory source object cho một file .java. */
    private static final class SourceObject extends SimpleJavaFileObject {
        private final String content;

        SourceObject(String filePath, String content) {
            super(URI.create("memsource:///" + filePath), Kind.SOURCE);
            this.content = content;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return content;
        }

        String path() {
            return uri.getPath().substring(1); // bỏ "/" đầu
        }
    }

    /** In-memory class object — bắt bytes khi javac ghi ra. */
    private static final class ClassObject extends SimpleJavaFileObject {
        private final String binaryName;
        private final SourceObject origin;
        private final Map<String, byte[]> classes;
        private final Map<String, String> classToSource;

        ClassObject(String binaryName, SourceObject origin,
                    Map<String, byte[]> classes, Map<String, String> classToSource) {
            super(URI.create("memclass:///" + binaryName.replace('.', '/') + ".class"), Kind.CLASS);
            this.binaryName = binaryName;
            this.origin = origin;
            this.classes = classes;
            this.classToSource = classToSource;
        }

        @Override
        public OutputStream openOutputStream() {
            return new ByteArrayOutputStream() {
                @Override
                public void close() {
                    byte[] bytes = toByteArray();
                    if (bytes.length > 0) {
                        classes.put(binaryName, bytes);
                        if (origin != null) classToSource.put(binaryName, origin.path());
                    }
                }
            };
        }
    }

    /**
     * Biên dịch một tập file nguồn. Nếu ToolProvider không có compiler (JRE —
     * Dockerfile production đang chạy JRE) ném IllegalStateException — caller
     * (SourceService) chuyển thành 501 có thông điệp rõ.
     */
    public static CompileOutput compile(Map<String, String> sourcesByPath) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException(
                    "JavaCompiler không khả dụng: server đang chạy JRE — cần image JDK (eclipse-temurin:…-jdk) cho luồng biên dịch động");
        }

        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Map<String, byte[]> classes = new LinkedHashMap<>();
        Map<String, String> classToSource = new LinkedHashMap<>();

        List<JavaFileObject> sources = new ArrayList<>();
        for (Map.Entry<String, String> e : sourcesByPath.entrySet()) {
            sources.add(new SourceObject(e.getKey(), e.getValue()));
        }

        try (JavaFileManager std = compiler.getStandardFileManager(diagnostics, Locale.ROOT, null)) {
            JavaFileManager fm = new ForwardingJavaFileManager<>(std) {
                @Override
                public JavaFileObject getJavaFileForOutput(Location location, String className,
                                                           JavaFileObject.Kind kind, FileObject sibling) {
                    return new ClassObject(className,
                            sibling instanceof SourceObject so ? so : null,
                            classes, classToSource);
                }
            };
            JavaCompiler.CompilationTask task = compiler.getTask(
                    null, fm, diagnostics,
                    List.of("--release", RELEASE_TARGET, "-proc:none"),
                    null, sources);
            boolean success = Boolean.TRUE.equals(task.call());

            List<CompileDiagnostic> list = new ArrayList<>();
            for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                boolean error = d.getKind() == Diagnostic.Kind.ERROR;
                String path = d.getSource() != null && d.getSource().toUri().getPath() != null
                        ? d.getSource().toUri().getPath().substring(1)
                        : "(không xác định)";
                list.add(new CompileDiagnostic(path, d.getLineNumber(), d.getColumnNumber(),
                        d.getMessage(Locale.ROOT), error, String.valueOf(d.getCode())));
            }
            return new CompileOutput(success, classes, classToSource, List.copyOf(list));
        } catch (IOException e) {
            throw new IllegalStateException("Không thể khởi tạo compiler manager: " + e.getMessage(), e);
        }
    }
}
