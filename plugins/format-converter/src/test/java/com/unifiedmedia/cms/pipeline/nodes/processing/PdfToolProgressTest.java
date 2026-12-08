package com.unifiedmedia.cms.pipeline.nodes.processing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * FIX-01 第七轮：OCR 页级进度流式上报与取消边界单测（不依赖外部 PDF 模型或本机环境）。
 */
class PdfToolProgressTest {
    @TempDir Path root;

    @Test
    void streamsIncrementalOcrPageProgressLinesAndIgnoresInvalidOrOutOfRangeLines() throws Exception {
        Path stderrLog = Files.createTempFile(root, "ocr-progress-", ".log");
        List<String> reported = Collections.synchronizedList(new ArrayList<>());
        String script = """
                printf '检测到3页无内嵌文字，开始OCR（引擎 rapidocr）\\n' >&2
                printf 'OCR进度 0/3\\n' >&2
                sleep 0.25
                printf 'OCR进度 1/3\\n' >&2
                printf 'OCR进度 99/3\\n' >&2
                printf 'OCR进度 2/0\\n' >&2
                sleep 0.25
                printf 'OCR进度 2/3\\n' >&2
                printf 'OCR进度 3/3\\n' >&2
                """;
        int exit = BookToolProcess.run(
                List.of("/bin/sh", "-c", script),
                Map.of(),
                () -> {},
                1,
                stderrLog,
                line -> PdfTool.parseOcrProgressLine(line,
                        (stage, done, total) -> reported.add(stage + ":" + done + "/" + total)));
        assertEquals(0, exit);
        assertEquals(List.of("OCR:0/3", "OCR:1/3", "OCR:2/3", "OCR:3/3"), reported);
    }

    @Test
    void cancellationMidOcrKillsChildAndStopsFurtherProgressCallbacks() throws Exception {
        Path stderrLog = Files.createTempFile(root, "ocr-cancel-", ".log");
        Path afterCancelMarker = root.resolve("after-cancel.marker");
        List<String> reported = Collections.synchronizedList(new ArrayList<>());
        AtomicBoolean cancelled = new AtomicBoolean(false);
        CountDownLatch sawPage1 = new CountDownLatch(1);

        String script = """
                printf 'OCR进度 0/3\\n' >&2
                printf 'OCR进度 1/3\\n' >&2
                sleep 5
                printf 'OCR进度 2/3\\n' >&2
                touch "$1"
                """;

        Runnable guard = () -> {
            if (cancelled.get()) {
                throw new CancellationException("cancelled mid-OCR");
            }
        };

        Thread cancelTrigger = new Thread(() -> {
            try {
                if (sawPage1.await(5, TimeUnit.SECONDS)) {
                    cancelled.set(true);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        cancelTrigger.start();

        assertThrows(CancellationException.class, () -> BookToolProcess.run(
                List.of("/bin/sh", "-c", script, "sh", afterCancelMarker.toString()),
                Map.of(),
                guard,
                1,
                stderrLog,
                line -> PdfTool.parseOcrProgressLine(line, (stage, done, total) -> {
                    reported.add(stage + ":" + done + "/" + total);
                    if (done == 1) {
                        sawPage1.countDown();
                    }
                })));

        cancelTrigger.join(5_000);
        assertTrue(sawPage1.getCount() == 0, "must observe incremental progress before cancellation");
        assertTrue(reported.contains("OCR:1/3"), "reported=" + reported);
        assertFalse(reported.contains("OCR:2/3"), "must not report progress after cancellation: " + reported);
        assertFalse(Files.exists(afterCancelMarker), "child process must be killed before post-cancel work");
    }
}
