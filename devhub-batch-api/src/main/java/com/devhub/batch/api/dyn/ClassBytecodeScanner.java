package com.devhub.batch.api.dyn;

import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Đọc tối thiểu định dạng .class (JVMS chapter 4) để trả lời 3 câu hỏi mà
 * luồng biên dịch động cần — mà KHÔNG cần nạp class (nạp class sẽ chạy static
 * initializer, tức là chạy mã người dùng TRƯỚC khi kiểm tra):
 *
 *  1. Tên class / superclass / abstract? → contract "extends Runner".
 *  2. Class nào được tham chiếu? → blocklist lớp cấm (spawn process, ghi file,
 *     network listener).
 *  3. Methodref nào gọi System.exit? → blocklist theo (class, method).
 *
 * Chỉ parse constant pool + access/this/super — không decompile bytecode, nên
 * đây là hàng rào DEMO-GUARD, không phải sandbox: mã vẫn có thể gián tiếp chạm
 * lớp cấm qua API không bị liệt kê. Giới hạn này ghi rõ trong PR/javadoc của
 * SourceService. Ref chỉ tính khi xuất hiện như CONSTANT_Class hoặc
 * Methodref/InterfaceMethodref — string literal trùng tên KHÔNG bị flags
 * (tránh false positive).
 */
public final class ClassBytecodeScanner {

    private ClassBytecodeScanner() {}

    /** Lớp cấm mức class: mọi tham chiếu đều bị chặn. */
    public static final List<String> FORBIDDEN_CLASSES = List.of(
            "java/lang/Runtime",
            "java/lang/ProcessBuilder",
            "java/lang/ProcessHandle",
            "java/io/FileOutputStream",
            "java/io/FileWriter",
            "java/io/RandomAccessFile",
            "java/nio/file/Files",
            "java/net/ServerSocket");

    /** Methodref cấm mức (class, method): System.exit giết worker JVM thật. */
    public static final List<String> FORBIDDEN_METHODS = List.of(
            "java/lang/System.exit");

    private static final int ACC_ABSTRACT = 0x0400;

    /** Thông tin tối thiểu của một file .class đã parse. */
    public record ClassInfo(String internalName, String superName, boolean isAbstract) {}

    /** Một tham chiếu vi phạm: kind = "CLASS" (internal name) | "METHOD" (class.method). */
    public record ForbiddenHit(String kind, String ref) {}

    public static ClassInfo parse(byte[] classBytes) throws IOException {
        Reader r = new Reader(classBytes);
        if (r.u4() != 0xCAFEBABE) throw new IOException("magic number sai — không phải file .class");
        r.u2(); // minor_version
        r.u2(); // major_version

        int cpCount = r.u2(); // pool_count = index cao nhất + 1
        String[] utf8 = new String[cpCount];
        int[] classIndex = new int[cpCount]; // CONSTANT_Class → name_index
        // (classIndex, nameAndTypeIndex) của Methodref/InterfaceMethodref
        List<int[]> pendingMethodRefs = new ArrayList<>();
        int[] natNameIndex = new int[cpCount]; // NameAndType → name_index

        int i = 1;
        while (i < cpCount) {
            int tag = r.u1();
            switch (tag) {
                case 1 -> { // CONSTANT_Utf8
                    int len = r.u2();
                    utf8[i] = r.utf8(len);
                }
                case 3, 4 -> r.skip(4); // Integer, Float
                case 5, 6 -> { r.skip(8); i++; } // Long, Double chiếm 2 slot pool
                case 7 -> classIndex[i] = r.u2(); // CONSTANT_Class
                case 8 -> r.skip(2); // String
                case 9 -> r.skip(4); // Fieldref (không quan tâm)
                case 10, 11 -> pendingMethodRefs.add(new int[]{r.u2(), r.u2()}); // Methodref, InterfaceMethodref
                case 12 -> { // NameAndType: name_index + descriptor_index (4 bytes)
                    natNameIndex[i] = r.u2();
                    r.skip(2);
                }
                case 15 -> r.skip(3); // MethodHandle
                case 16, 19, 20 -> r.skip(2); // MethodType, Module, Package
                case 17, 18 -> r.skip(4); // Dynamic, InvokeDynamic
                default -> throw new IOException("constant pool tag lạ: " + tag);
            }
            i++;
        }

        // resolve tên class từ CONSTANT_Class (name_index → Utf8)
        String[] classNames = new String[cpCount];
        for (int c = 1; c < cpCount; c++) {
            if (classIndex[c] > 0 && classIndex[c] < cpCount) {
                classNames[c] = utf8[classIndex[c]];
            }
        }

        int accessFlags = r.u2();
        int thisClassIndex = r.u2();
        int superClassIndex = r.u2();
        String internalName = thisClassIndex < cpCount ? classNames[thisClassIndex] : null;
        String superName = superClassIndex > 0 && superClassIndex < cpCount ? classNames[superClassIndex] : null;
        if (internalName == null) throw new IOException("không đọc được this_class");
        return new ClassInfo(internalName, superName, (accessFlags & ACC_ABSTRACT) != 0);
    }

    /**
     * Quét constant pool, trả về mọi tham chiếu vi phạm blocklist. Class refs
     * resolve từ CONSTANT_Class (string literal trùng tên không tính); method
     * refs từ Methodref/InterfaceMethodref (class + tên method).
     */
    public static List<ForbiddenHit> forbiddenReferences(byte[] classBytes) throws IOException {
        Reader r = new Reader(classBytes);
        if (r.u4() != 0xCAFEBABE) throw new IOException("magic number sai — không phải file .class");
        r.u2();
        r.u2();

        int cpCount = r.u2();
        String[] utf8 = new String[cpCount];
        int[] classIndex = new int[cpCount];
        List<int[]> pendingMethodRefs = new ArrayList<>();
        int[] natNameIndex = new int[cpCount];

        int i = 1;
        while (i < cpCount) {
            int tag = r.u1();
            switch (tag) {
                case 1 -> {
                    int len = r.u2();
                    utf8[i] = r.utf8(len);
                }
                case 3, 4 -> r.skip(4);
                case 5, 6 -> { r.skip(8); i++; }
                case 7 -> classIndex[i] = r.u2();
                case 8 -> r.skip(2);
                case 9 -> r.skip(4);
                case 10, 11 -> pendingMethodRefs.add(new int[]{r.u2(), r.u2()});
                case 12 -> { // NameAndType: name_index + descriptor_index (4 bytes)
                    natNameIndex[i] = r.u2();
                    r.skip(2);
                }
                case 15 -> r.skip(3);
                case 16, 19, 20 -> r.skip(2);
                case 17, 18 -> r.skip(4);
                default -> throw new IOException("constant pool tag lạ: " + tag);
            }
            i++;
        }

        String[] classNames = new String[cpCount];
        for (int c = 1; c < cpCount; c++) {
            if (classIndex[c] > 0 && classIndex[c] < cpCount) {
                classNames[c] = utf8[classIndex[c]];
            }
        }

        Set<String> classNamesSet = new LinkedHashSet<>();
        for (String cn : classNames) {
            if (cn != null) classNamesSet.add(cn);
        }

        List<ForbiddenHit> hits = new ArrayList<>();
        for (String cn : classNamesSet) {
            if (FORBIDDEN_CLASSES.contains(cn)) {
                hits.add(new ForbiddenHit("CLASS", cn));
            }
        }
        for (int[] ref : pendingMethodRefs) {
            int classIdx = ref[0];
            int natIdx = ref[1];
            if (classIdx <= 0 || classIdx >= cpCount || natIdx <= 0 || natIdx >= cpCount) continue;
            String cn = classNames[classIdx];
            String methodName = natNameIndex[natIdx] < cpCount ? utf8[natNameIndex[natIdx]] : null;
            if (cn == null || methodName == null) continue;
            String full = cn + "." + methodName;
            if (FORBIDDEN_METHODS.contains(full)) {
                hits.add(new ForbiddenHit("METHOD", full));
            }
        }
        return List.copyOf(hits);
    }

    /** Đọc byte theo big-endian, giới hạn đúng buffer — sai format thì fail fast. */
    private static final class Reader {
        private final byte[] data;
        private int pos;

        Reader(byte[] data) {
            this.data = data;
        }

        int u1() throws IOException {
            if (pos >= data.length) throw new EOFException("class file kết thúc sớm");
            return data[pos++] & 0xFF;
        }

        int u2() throws IOException {
            if (pos + 2 > data.length) throw new EOFException("class file kết thúc sớm");
            int v = ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
            pos += 2;
            return v;
        }

        int u4() throws IOException {
            if (pos + 4 > data.length) throw new EOFException("class file kết thúc sớm");
            int v = ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
                    | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
            pos += 4;
            return v;
        }

        void skip(int n) throws IOException {
            if (pos + n > data.length) throw new EOFException("class file kết thúc sớm");
            pos += n;
        }

        String utf8(int len) throws IOException {
            if (pos + len > data.length) throw new EOFException("class file kết thúc sớm");
            String s = new String(data, pos, len, StandardCharsets.UTF_8);
            pos += len;
            return s;
        }
    }
}
