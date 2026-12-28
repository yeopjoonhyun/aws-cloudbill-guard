package com.cloudbillguard.ai;

import com.cloudbillguard.ai.AnomalyContext.Finding;
import com.cloudbillguard.ai.ClaimVerifier.*;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class SummaryFallback {
    record Outcome(String source, AiReport report) {}

    @FunctionalInterface
    interface Provider {
        AiReport generate(List<Finding> findings) throws IOException;
    }

    static Outcome run(List<Finding> findings) throws IOException {
        return select(findings, SummaryFallback::muse, LocalSummary::askQwen, new FallbackMetrics());
    }

    static Outcome select(List<Finding> findings, Provider muse, Provider qwen) throws IOException {
        return select(findings, muse, qwen, null);
    }

    private static Outcome select(List<Finding> findings, Provider muse, Provider qwen,
                                  FallbackMetrics metrics) throws IOException {
        for (String source : List.of("muse", "qwen3.6")) {
            long start = System.nanoTime();
            try {
                AiReport report = (source.equals("muse") ? muse : qwen).generate(findings);
                LocalSummary.validate(findings, report);
                if (metrics != null) {
                    metrics.attempt(source, System.nanoTime() - start, null);
                    metrics.finish(source);
                }
                return new Outcome(source, report);
            } catch (IOException e) {
                if (Thread.currentThread().isInterrupted()) throw e;
                if (metrics != null) metrics.attempt(source, System.nanoTime() - start, e);
                System.err.println(source + " 실패 → " + (source.equals("muse") ? "qwen3.6" : "SQL")
                        + " (" + e.getMessage() + ")");
            }
        }
        var report = new AiReport(findings.stream().map(f -> new AiItem(
                f.ref(), f.alias(), f.service(), f.date().toString(), "비용 급증이 감지되었습니다.",
                List.of("원인 미확인"), List.of("서비스 사용량을 확인하세요."),
                List.of(new Evidence("그날 비용", f.facts().get("그날 비용").doubleValue())))).toList());
        LocalSummary.validate(findings, report);
        if (metrics != null) metrics.finish("sql");
        return new Outcome("sql", report);
    }

    private static boolean listening() {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", LocalSummary.MUSE_PORT), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static AiReport muse(List<Finding> findings) throws IOException {
        if (listening()) return LocalSummary.ask(findings, LocalSummary.MUSE_PORT);
        var model = Path.of(System.getenv().getOrDefault("MUSE_GGUF",
                System.getProperty("user.home") + "/Models/muse-bench/Muse-Glimmer-1.5-30B-INT4-Q4_K.gguf"));
        if (!Files.isRegularFile(model)) throw new IOException("Muse GGUF 파일 없음");
        var server = new ProcessBuilder("llama-server", "-m", model.toString(), "--host", "127.0.0.1",
                "--port", Integer.toString(LocalSummary.MUSE_PORT), "-c", "4096", "-np", "1",
                "-ngl", "99", "--reasoning-budget", "0").redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        var shutdown = new Thread(server::destroy);
        Runtime.getRuntime().addShutdownHook(shutdown);
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
            while (server.isAlive() && System.nanoTime() < deadline) {
                if (listening()) {
                    var connection = (java.net.HttpURLConnection) java.net.URI.create(
                            "http://127.0.0.1:" + LocalSummary.MUSE_PORT + "/health").toURL().openConnection();
                    connection.setConnectTimeout(1000);
                    connection.setReadTimeout(2000);
                    connection.setInstanceFollowRedirects(false);
                    try {
                        if (connection.getResponseCode() == 200)
                            return LocalSummary.ask(findings, LocalSummary.MUSE_PORT);
                    } finally {
                        connection.disconnect();
                    }
                }
                Thread.sleep(500);
            }
            throw new IOException("Muse 서버 준비 실패");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Muse 시작 중단", e);
        } finally {
            server.destroy();
            try {
                if (!server.waitFor(5, TimeUnit.SECONDS)) server.destroyForcibly().waitFor();
            } catch (InterruptedException e) {
                server.destroyForcibly();
                Thread.currentThread().interrupt();
            }
            Runtime.getRuntime().removeShutdownHook(shutdown);
        }
    }
}
