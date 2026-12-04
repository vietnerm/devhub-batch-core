package com.devhub.batch.api.service;

import com.devhub.batch.api.dao.SourceFileDao;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Đóng gói task thành dự án Maven chuẩn (file .zip trong bộ nhớ):
 *
 *  - pom.xml / README.md từ template trong resources/export (main class =
 *    CLI của lõi com.devhub.batch.core.cli.App — daemon/migrate/add/run).
 *  - src/main/java/<FILE_PATH> nguyên văn từ DB (không format lại).
 *  - sql/ chứa toàn bộ migration V*.sql của lõi — đóng gói bằng cách liệt kê
 *    classpath db/migration (giống cách DatabaseMigrator quét, chạy được cả
 *    trong fat-jar lẫn target/classes).
 *
 * Hợp đồng "deploy là chạy được": chỉ export khi toàn bộ file của task đã
 * COMPILED (SourceService kiểm tra) — pom khớp baseline Java 21 và phiên bản
 * core đang chạy.
 */
@Service
public class ProjectExporter {

    /** Phải khớp <version> của devhub-batch-core (root pom) — bump cùng core. */
    public static final String CORE_VERSION = "2.0.0";

    private static final String MIGRATION_DIR = "db/migration";

    public byte[] export(String taskName, List<SourceFileDao.SourceRow> files) {
        if (files == null || files.isEmpty()) {
            throw ApiException.badRequest("Task chưa có file nguồn nào để export");
        }
        String artifactId = slug(taskName);
        String entryClassDots = firstEntryClass(files);

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
            String pom = replaceAll(template("pom-template.xml"), "{{ARTIFACT_ID}}", artifactId)
                    .replace("{{PROJECT_TITLE}}", taskName == null ? "Batch project" : taskName)
                    .replace("{{CORE_VERSION}}", CORE_VERSION);
            putText(zip, "pom.xml", pom);

            putText(zip, "README.md", template("README-template.md")
                    .replace("{{PROJECT_TITLE}}", taskName == null ? "Batch project" : taskName)
                    .replace("{{ARTIFACT_ID}}", artifactId)
                    .replace("{{CORE_VERSION}}", CORE_VERSION)
                    .replace("{{ENTRY_CLASS_DOTS}}", entryClassDots.replace('/', '.')));

            putText(zip, "config.properties", template("config.properties"));
            putText(zip, "Dockerfile", template("Dockerfile"));

            // Mã nguồn: nguyên văn từ DB, đường dẫn src/main/java/<FILE_PATH>.
            for (SourceFileDao.SourceRow f : files) {
                putText(zip, "src/main/java/" + f.filePath(), f.content() == null ? "" : f.content());
            }

            // Migration gốc của lõi — đứng đầu SQL để `migrate` trên dự án
            // export có đúng lịch sử schema như DB của scheduler.
            for (String script : listMigrationScripts()) {
                putBytes(zip, "sql/" + script, readResource(MIGRATION_DIR + "/" + script));
            }

            zip.finish();
        } catch (IOException e) {
            throw new IllegalStateException("Không thể tạo zip export: " + e.getMessage(), e);
        }
        return buffer.toByteArray();
    }

    private static void putText(ZipOutputStream zip, String name, String content) throws IOException {
        putBytes(zip, name, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void putBytes(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }

    /** artifactId từ tên task: chữ thường, chỉ [a-z0-9-], tối đa 48 ký tự. */
    public static String slug(String taskName) {
        String s = taskName == null ? "batch" : taskName.toLowerCase().trim()
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "batch-project" : s.substring(0, Math.min(s.length(), 48));
    }

    static String firstEntryClass(List<SourceFileDao.SourceRow> files) {
        for (SourceFileDao.SourceRow f : files) {
            if (f.entryClass() != null && !f.entryClass().isBlank()) return f.entryClass();
        }
        return "(chưa xác định)";
    }

    /**
     * Liệt kê tên script migration trên classpath (chạy được cả khi resources
     * là directory (mvn test) và khi nằm trong fat-jar (production)).
     */
    static List<String> listMigrationScripts() throws IOException {
        List<String> names = new ArrayList<>();
        Enumeration<URL> roots = ProjectExporter.class.getClassLoader().getResources(MIGRATION_DIR);
        while (roots.hasMoreElements()) {
            URL root = roots.nextElement();
            if ("jar".equals(root.getProtocol())) {
                JarURLConnection conn = (JarURLConnection) root.openConnection();
                try (JarFile jar = conn.getJarFile()) {
                    Enumeration<JarEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        String name = entries.nextElement().getName();
                        if (name.startsWith(MIGRATION_DIR + "/") && name.endsWith(".sql")
                                && !name.equals(MIGRATION_DIR + "/")) {
                            names.add(name.substring(MIGRATION_DIR.length() + 1));
                        }
                    }
                }
            } else if ("file".equals(root.getProtocol())) {
                try {
                    java.io.File dir = new java.io.File(root.toURI());
                    java.io.File[] children = dir.listFiles((d, n) -> n.endsWith(".sql"));
                    if (children != null) {
                        for (java.io.File f : children) names.add(f.getName());
                    }
                } catch (java.net.URISyntaxException e) {
                    throw new IOException("classpath URL không chuyển được thành đường dẫn file: " + root, e);
                }
            }
        }
        names.sort(String::compareTo);
        return names;
    }

    private static byte[] readResource(String path) {
        // ClassLoader.getResourceAsStream không nhận leading '/' (khác Class).
        String classpathPath = path.startsWith("/") ? path.substring(1) : path;
        try (InputStream is = ProjectExporter.class.getClassLoader().getResourceAsStream(classpathPath)) {
            if (is == null) throw new IllegalStateException("Thiếu resource: " + classpathPath);
            return is.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("Không đọc được resource: " + classpathPath, e);
        }
    }

    private static String replaceAll(String template, String key, String value) {
        return template.replace(key, value);
    }

    private static String template(String name) {
        return new String(readResource("/export/" + name), StandardCharsets.UTF_8);
    }
}
