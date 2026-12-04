package com.devhub.batch.api.dyn;

import java.util.Map;

/**
 * ClassLoader nạp class từ byte[] trong bộ nhớ (không ghi đĩa). Parent là
 * classloader của api module — class do người dùng biên dịch thấy được
 * {@code com.devhub.batch.core.Runner} và các thư viện của server.
 *
 * Mỗi lần chạy/kiểm tra nên tạo instance riêng và bỏ đi sau dùng (không có
 * cơ chế unload class trên JVM hiện đại — GC chỉ giải phóng khi loader không
 * còn được tham chiếu; giữ loader cục bộ trong method scope đảm bảo điều đó).
 */
public final class MemoryClassLoader extends ClassLoader {

    private final Map<String, byte[]> classes;

    public MemoryClassLoader(Map<String, byte[]> classes, ClassLoader parent) {
        super(parent);
        this.classes = Map.copyOf(classes);
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        byte[] bytes = classes.get(name);
        if (bytes == null) throw new ClassNotFoundException(name);
        return defineClass(name, bytes, 0, bytes.length);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        // Class của server/loader cha luôn ưu tiên — tránh user shadow
        // com.devhub.batch.core.Runner hoặc java.* bằng class tự định nghĩa.
        try {
            Class<?> c = findLoadedClass(name);
            if (c == null) c = getParent().loadClass(name);
            if (resolve) resolveClass(c);
            return c;
        } catch (ClassNotFoundException parentMiss) {
            return super.loadClass(name, resolve); // rơi về findClass của chính loader này
        }
    }
}
