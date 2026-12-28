package com.cloudbillguard.ai;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FallbackMetricsTest {
    @Test void accumulatesAcrossRunsWithoutPublishingErrorDetails(@TempDir Path dir) throws IOException {
        var first = new FallbackMetrics();
        first.attempt("muse", 2_000_000, new FallbackMetrics.InvalidResponse("private"));
        first.attempt("qwen3.6", 4_000_000, new IOException("private"));
        first.write(dir, "sql");
        var next = new FallbackMetrics();
        next.attempt("muse", 3_000_000, null);
        next.write(dir, "muse");
        var metrics = Files.readString(dir.resolve("metrics.prom"));
        assertFalse(metrics.contains("private"));
        assertTrue(metrics.contains("attempts_total{model=\"muse\",result=\"invalid\"} 1"));
        assertTrue(metrics.contains("attempts_total{model=\"qwen3.6\",result=\"error\"} 1"));
        assertTrue(metrics.contains("duration_milliseconds_total{model=\"muse\"} 5"));
        assertTrue(metrics.contains("last_source{model=\"sql\"} 0"));
        assertTrue(metrics.contains("last_source{model=\"muse\"} 1"));
        assertTrue(metrics.contains("transitions_total{model=\"muse\"} 1"));
    }
}
