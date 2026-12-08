package com.unifiedmedia.cms.audiobook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.MediaProbe;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AudiobookProbeTest {
    @TempDir
    Path fixtureDirectory;

    private final AudiobookProbe probe = new AudiobookProbe(new ObjectMapper(), "ffprobe");

    @BeforeAll
    static void requireAudioTools() {
        assumeTrue(available("ffmpeg") && available("ffprobe"), "生成和读取测试音频需要 FFmpeg 及 ffprobe");
    }

    @Test
    void readsTrackNumbersFromSeparateMp3FilesWithoutTreatingArtistAsNarrator() throws Exception {
        Path first = fixtureDirectory.resolve("10.mp3");
        Path second = fixtureDirectory.resolve("2.mp3");
        generate(first, "-c:a", "libmp3lame", "-metadata", "title=Opening",
                "-metadata", "album=Test Book", "-metadata", "author=Test Author",
                "-metadata", "artist=Example Artist", "-metadata", "album_artist=Example Album Artist",
                "-metadata", "comment=Opening notes", "-metadata", "disc=1/2", "-metadata", "track=2/12");
        generate(second, "-c:a", "libmp3lame", "-metadata", "album=Test Book",
                "-metadata", "narrator=Test Narrator", "-metadata", "disc=2/2", "-metadata", "track=10/12");

        var opening = probe.inspect(first, "10.mp3");
        var later = probe.inspect(second, "2.MP3");
        assertEquals("Opening", opening.title());
        assertEquals("Test Book", opening.metadata().album());
        assertEquals("Test Author", opening.metadata().author());
        assertEquals("Example Artist", opening.metadata().artist());
        assertEquals("Example Album Artist", opening.metadata().albumArtist());
        assertEquals("Opening notes", opening.metadata().description());
        assertNull(opening.metadata().narrator());
        assertEquals(1, opening.discNumber());
        assertEquals(2, opening.trackNumber());
        assertTrue(opening.durationMillis() >= 900 && opening.durationMillis() <= 1200);
        assertTrue(opening.chapters().isEmpty());
        assertEquals("Test Narrator", later.metadata().narrator());
        assertNull(later.metadata().author());
        assertEquals(2, later.discNumber());
        assertEquals(10, later.trackNumber());
    }

    @Test
    void readsActualEmbeddedM4bChapterTimesAndExplicitNarrator() throws Exception {
        Path metadata = Files.writeString(fixtureDirectory.resolve("chapters.txt"), """
                ;FFMETADATA1
                title=Chapter Book
                author=Test Writer
                narrator=Test Narrator
                [CHAPTER]
                TIMEBASE=1/1000
                START=0
                END=400
                title=First chapter
                [CHAPTER]
                TIMEBASE=1/1000
                START=400
                END=1000
                title=Second chapter
                """);
        Path file = fixtureDirectory.resolve("book.m4b");
        generate(file, "-f", "ffmetadata", "-i", metadata.toString(), "-map_metadata", "1",
                "-map_chapters", "1", "-c:a", "aac", "-movflags", "use_metadata_tags");

        var result = probe.inspect(file, "book.m4b");
        assertEquals("Chapter Book", result.title());
        assertEquals("Test Writer", result.metadata().author());
        assertEquals("Test Narrator", result.metadata().narrator());
        assertEquals(List.of(new MediaProbe.Chapter("First chapter", 0, 400L),
                new MediaProbe.Chapter("Second chapter", 400, 1000L)), result.chapters());
    }

    @Test
    void refusesUnsupportedAndRenamedCorruptInput() throws Exception {
        Path corrupt = Files.writeString(fixtureDirectory.resolve("corrupt.m4b"), "not an audio container");
        assertThrows(IllegalArgumentException.class, () -> probe.inspect(corrupt, "corrupt.m4b"));
        assertThrows(IllegalArgumentException.class, () -> probe.inspect(corrupt, "corrupt.zip"));
    }

    private static void generate(Path output, String... arguments) throws Exception {
        var command = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
                "-f", "lavfi", "-i", "sine=frequency=440:duration=1"));
        command.addAll(List.of(arguments));
        command.add(output.toString());
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "生成测试音频超时");
            assertEquals(0, process.exitValue(), () -> {
                try {
                    return new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                } catch (IOException failure) {
                    return failure.getMessage();
                }
            });
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private static boolean available(String executable) {
        try {
            var process = new ProcessBuilder(executable, "-version")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                return process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0;
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } catch (IOException failure) {
            return false;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
