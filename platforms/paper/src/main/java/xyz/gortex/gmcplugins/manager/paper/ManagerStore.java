// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.manager.paper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class ManagerStore {
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private final Path file;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(action ->
            new Thread(action, "G-Manager-storage"));
    private volatile Map<String, String> records;
    private CompletableFuture<Map<String, String>> pending;
    private Consumer<Boolean> completion;

    ManagerStore(Path file, Consumer<Boolean> loaded) {
        this.file = file;
        this.completion = loaded;
        pending = CompletableFuture.supplyAsync(() -> {
            try {
                return read();
            } catch (IOException failure) {
                throw new CompletionException(failure);
            }
        }, worker);
    }

    Map<String, String> snapshot() {
        return records;
    }

    boolean change(String key, String value, Consumer<Boolean> finished) {
        if (records == null || pending != null) {
            return false;
        }
        Map<String, String> next = new HashMap<>(records);
        if (value == null) {
            next.remove(key);
        } else {
            next.put(key, value);
        }
        completion = finished;
        pending = CompletableFuture.supplyAsync(() -> {
            try {
                write(next);
                return next;
            } catch (IOException failure) {
                throw new CompletionException(failure);
            }
        }, worker);
        return true;
    }

    void tick() {
        if (pending == null || !pending.isDone()) {
            return;
        }
        boolean success = !pending.isCompletedExceptionally();
        if (success) {
            records = Collections.unmodifiableMap(pending.join());
        }
        pending = null;
        Consumer<Boolean> finished = completion;
        completion = null;
        finished.accept(success);
    }

    void stop() {
        worker.shutdown();
    }

    private Map<String, String> read() throws IOException {
        Map<String, String> result = new HashMap<>();
        if (Files.notExists(file)) {
            return result;
        }
        if (!Files.isRegularFile(file)) {
            throw new IOException("Ожидается файл данных.");
        }
        Properties properties = new Properties();
        byte[] buffer = new byte[MAX_BYTES + 1];
        int used = 0;
        try (InputStream input = Files.newInputStream(file)) {
            while (used < buffer.length) {
                int count = input.read(buffer, used, buffer.length - used);
                if (count < 0) {
                    break;
                }
                used += count;
            }
        }
        if (used > MAX_BYTES) {
            throw new IOException("Хранилище превышает 2 МиБ.");
        }
        properties.load(new ByteArrayInputStream(buffer, 0, used));
        properties.forEach((key, value) -> result.put((String) key, (String) value));
        return result;
    }

    private void write(Map<String, String> rows) throws IOException {
        Properties properties = new Properties();
        properties.putAll(rows);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        properties.store(output, "G-Manager");
        if (output.size() > MAX_BYTES) {
            throw new IOException("Хранилище превышает 2 МиБ.");
        }
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), "gmanager-", ".tmp");
        try {
            Files.write(temp, output.toByteArray());
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
