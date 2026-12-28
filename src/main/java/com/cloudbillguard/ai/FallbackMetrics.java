package com.cloudbillguard.ai;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

final class FallbackMetrics {
    private final Map<String, Long> increments = new TreeMap<>();

    static class InvalidResponse extends IOException {
        InvalidResponse(String message) { super(message); }
        InvalidResponse(String message, Throwable cause) { super(message, cause); }
    }

    void attempt(String model, long nanos, IOException failure) {
        String result = failure == null ? "success" :
                failure instanceof InvalidResponse ? "invalid" : "error";
        add("attempts_total", model, result, 1);
        add("duration_milliseconds_total", model, null, nanos / 1_000_000);
        if (failure != null) add("transitions_total", model, null, 1);
    }

    private void add(String metric, String model, String result, long value) {
        String key = "cloudbill_fallback_" + metric + "{model=\"" + model + "\""
                + (result == null ? "" : ",result=\"" + result + "\"") + "}";
        increments.merge(key, value, Long::sum);
    }

    void finish(String source) {
        try {
            String mode = "1".equals(System.getenv("CLOUDBILL_DRILL")) ? "drill" : "live";
            write(Path.of("data", "fallback-metrics", mode), source);
        } catch (IOException | RuntimeException e) {
            System.err.println("Fallback 지표 저장 실패: " + e.getMessage());
        }
    }

    synchronized static void persist(Path dir, Map<String, Long> changes, String source) throws IOException {
        Files.createDirectories(dir);
        Path target = dir.resolve("metrics.prom");
        try (var channel = FileChannel.open(dir.resolve(".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            var values = new TreeMap<String, Long>();
            if (Files.exists(target)) {
                for (String line : Files.readAllLines(target)) {
                    int split = line.lastIndexOf(' ');
                    values.put(line.substring(0, split), Long.parseLong(line.substring(split + 1)));
                }
            }
            changes.forEach((key, delta) -> values.merge(key, delta, Long::sum));
            for (String model : List.of("muse", "qwen3.6", "sql"))
                values.put("cloudbill_fallback_last_source{model=\"" + model + "\"}", model.equals(source) ? 1L : 0L);
            values.put("cloudbill_fallback_last_run_seconds", System.currentTimeMillis() / 1000);
            var tmp = dir.resolve(".next");
            Files.write(tmp, values.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList());
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    void write(Path dir, String source) throws IOException {
        for (String model : List.of("muse", "qwen3.6")) {
            for (String result : List.of("success", "invalid", "error"))
                add("attempts_total", model, result, 0);
            add("duration_milliseconds_total", model, null, 0);
            add("transitions_total", model, null, 0);
        }
        add("selected_total", source, null, 1);
        persist(dir, increments, source);
    }
}
