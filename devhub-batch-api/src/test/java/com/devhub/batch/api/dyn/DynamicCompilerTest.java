package com.devhub.batch.api.dyn;

import com.devhub.batch.core.Runner;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Luồng biên dịch động in-memory: compile từ chuỗi → quét blocklist trên
 * bytecode → nạp class qua MemoryClassLoader → chạy được như Runner thật.
 * Không DB, không đĩa — toàn bộ trong bộ nhớ (ToolProvider của JDK test).
 */
class DynamicCompilerTest {

    private static final String SAMPLE_JOB = """
            package com.devhub.demo;

            import com.devhub.batch.core.Runner;

            public class SampleJob extends Runner {
                @Override
                public void run() throws Exception {
                    log("hello " + Helper.message());
                }
            }
            """;

    private static final String HELPER = """
            package com.devhub.demo;

            public final class Helper {
                private Helper() {}
                public static String message() { return "ok"; }
            }
            """;

    @Test
    void compile_multiFile_producesClassBytesWithOriginMapping() {
        DynamicCompiler.CompileOutput out = DynamicCompiler.compile(Map.of(
                "com/devhub/demo/SampleJob.java", SAMPLE_JOB,
                "com/devhub/demo/Helper.java", HELPER));

        assertTrue(out.ok(), "diagnostics: " + out.diagnostics());
        assertTrue(out.classes().containsKey("com.devhub.demo.SampleJob"));
        assertTrue(out.classes().containsKey("com.devhub.demo.Helper"));
        assertEquals("com/devhub/demo/SampleJob.java", out.classToSource().get("com.devhub.demo.SampleJob"));
        assertEquals("com/devhub/demo/Helper.java", out.classToSource().get("com.devhub.demo.Helper"));
    }

    @Test
    void compile_syntaxError_reportsLineAndColumn() {
        String broken = """
                package com.devhub.demo;

                import com.devhub.batch.core.Runner;

                public class BrokenJob extends Runner {
                    @Override
                    public void run() throws Exception {
                        log("thiếu dấu chấm phẩy")
                    }
                }
                """;
        DynamicCompiler.CompileOutput out = DynamicCompiler.compile(
                Map.of("com/devhub/demo/BrokenJob.java", broken));

        assertFalse(out.ok());
        assertTrue(out.diagnostics().stream().anyMatch(DynamicCompiler.CompileDiagnostic::isError));
        DynamicCompiler.CompileDiagnostic first = out.diagnostics().stream()
                .filter(DynamicCompiler.CompileDiagnostic::isError).findFirst().orElseThrow();
        assertEquals("com/devhub/demo/BrokenJob.java", first.filePath());
        assertTrue(first.line() >= 8, "lỗi phải báo đúng dòng: " + first.line());
        assertTrue(first.column() > 0);
    }

    @Test
    void compiledClass_loadsAndRuns_likeRealRunner() throws Exception {
        DynamicCompiler.CompileOutput out = DynamicCompiler.compile(
                Map.of("com/devhub/demo/SampleJob.java", SAMPLE_JOB,
                        "com/devhub/demo/Helper.java", HELPER));
        assertTrue(out.ok());

        MemoryClassLoader loader = new MemoryClassLoader(out.classes(), DynamicCompilerTest.class.getClassLoader());
        Class<?> clazz = loader.loadClass("com.devhub.demo.SampleJob");
        // Contract của lõi: class do người dùng biên dịch ÉP KIỂU được về Runner
        assertTrue(Runner.class.isAssignableFrom(clazz));
        Runner job = (Runner) clazz.getDeclaredConstructor().newInstance();
        job.execute("sample-task");
        assertEquals(0, job.getReturnCode(), "log: " + job.getLog());
        assertTrue(job.getLog().contains("hello ok"));
    }

    @Test
    void scanner_parsesSuperclassAndAbstract_withoutLoadingClass() throws Exception {
        // SampleJob tham chiếu Helper → phải compile đủ 2 file mới có bytes
        DynamicCompiler.CompileOutput out = DynamicCompiler.compile(Map.of(
                "com/devhub/demo/SampleJob.java", SAMPLE_JOB,
                "com/devhub/demo/Helper.java", HELPER));
        byte[] bytes = out.classes().get("com.devhub.demo.SampleJob");
        assertNotNull(bytes);

        ClassBytecodeScanner.ClassInfo info = ClassBytecodeScanner.parse(bytes);
        assertEquals("com/devhub/demo/SampleJob", info.internalName());
        assertEquals("com/devhub/batch/core/Runner", info.superName());
        assertFalse(info.isAbstract());

        // Helper không extends Runner → không được tính là entry
        byte[] helperBytes = DynamicCompiler.compile(
                Map.of("com/devhub/demo/Helper.java", HELPER)).classes().get("com.devhub.demo.Helper");
        assertEquals("java/lang/Object", ClassBytecodeScanner.parse(helperBytes).superName());
    }

    @Test
    void scanner_blocksRuntimeReference_butNotStringLiteral() throws Exception {
        String execJob = """
                package com.devhub.demo;

                import com.devhub.batch.core.Runner;

                public class ExecJob extends Runner {
                    @Override
                    public void run() throws Exception {
                        Runtime.getRuntime().exec("rm -rf /");
                    }
                }
                """;
        byte[] bytes = DynamicCompiler.compile(Map.of("com/devhub/demo/ExecJob.java", execJob))
                .classes().get("com.devhub.demo.ExecJob");
        assertNotNull(bytes);
        List<ClassBytecodeScanner.ForbiddenHit> hits = ClassBytecodeScanner.forbiddenReferences(bytes);
        assertTrue(hits.stream().anyMatch(h -> "CLASS".equals(h.kind())
                        && "java/lang/Runtime".equals(h.ref())),
                "phải bắt được tham chiếu Runtime: " + hits);
    }

    @Test
    void scanner_blocksSystemExit_asMethodRef() throws Exception {
        String exitJob = """
                package com.devhub.demo;

                import com.devhub.batch.core.Runner;

                public class ExitJob extends Runner {
                    @Override
                    public void run() throws Exception {
                        System.exit(1);
                    }
                }
                """;
        byte[] bytes = DynamicCompiler.compile(Map.of("com/devhub/demo/ExitJob.java", exitJob))
                .classes().get("com.devhub.demo.ExitJob");
        List<ClassBytecodeScanner.ForbiddenHit> hits = ClassBytecodeScanner.forbiddenReferences(bytes);
        assertTrue(hits.stream().anyMatch(h -> "METHOD".equals(h.kind())
                        && "java/lang/System.exit".equals(h.ref())),
                "System.exit phải bị chặn mức method: " + hits);
    }

    @Test
    void scanner_ignoresStringLiteralLookingLikeForbiddenClass() throws Exception {
        String benignJob = """
                package com.devhub.demo;

                import com.devhub.batch.core.Runner;

                public class BenignJob extends Runner {
                    @Override
                    public void run() throws Exception {
                        log("tài liệu cấm dùng java/lang/Runtime trực tiếp");
                    }
                }
                """;
        byte[] bytes = DynamicCompiler.compile(Map.of("com/devhub/demo/BenignJob.java", benignJob))
                .classes().get("com.devhub.demo.BenignJob");
        assertTrue(ClassBytecodeScanner.forbiddenReferences(bytes).isEmpty(),
                "string literal trùng tên class không được flags (false positive)");
    }
}
