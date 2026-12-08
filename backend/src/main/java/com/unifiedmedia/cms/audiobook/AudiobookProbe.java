package com.unifiedmedia.cms.audiobook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.spi.MediaProbe;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Reads labels and timings from a staged, local audiobook file. It never modifies the audio.
 */
@Component
public class AudiobookProbe implements MediaProbe {
    private static final int MAX_OUTPUT_BYTES = 1024 * 1024;
    private static final int TIMEOUT_SECONDS = 15;
    private static final int MAX_TAG_LENGTH = 512;
    private static final String ENTRIES =
            "format=duration,format_name:format_tags:stream=codec_type,duration:stream_tags:chapter=start_time,end_time:chapter_tags";

    private final ObjectMapper mapper;
    private final String ffprobe;

    public AudiobookProbe(ObjectMapper mapper, @Value("${cms.audiobook.ffprobe:ffprobe}") String ffprobe) {
        this.mapper = mapper;
        this.ffprobe = ffprobe;
    }

    @Override
    public Result inspect(Path stagedFile, String originalName) {
        String name = originalName.toLowerCase(Locale.ROOT);
        String format;
        if (name.endsWith(".mp3")) {
            format = "mp3";
        } else if (name.endsWith(".m4b")) {
            format = "mov";
        } else {
            throw new IllegalArgumentException("有声书目前支持 MP3 和 M4B 文件");
        }

        Process process;
        try {
            process = new ProcessBuilder(ffprobe, "-v", "error", "-protocol_whitelist", "file",
                    "-format_whitelist", format, "-select_streams", "a:0", "-show_entries", ENTRIES,
                    "-of", "json", stagedFile.toAbsolutePath().toString())
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException failure) {
            throw new IllegalStateException("无法启动有声书分析工具 ffprobe，请检查安装和配置", failure);
        }

        try {
            var read = new FutureTask<>(() -> {
                try (var output = process.getInputStream()) {
                    return output.readNBytes(MAX_OUTPUT_BYTES + 1);
                }
            });
            var reader = new Thread(read, "audiobook-probe");
            reader.setDaemon(true);
            reader.start();
            byte[] bytes = read.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (bytes.length > MAX_OUTPUT_BYTES) {
                throw new IllegalArgumentException("有声书文件的标签或章节资料过大");
            }
            if (!process.waitFor(1, TimeUnit.SECONDS)) {
                throw new IllegalStateException("读取有声书资料超时");
            }
            if (process.exitValue() != 0) {
                throw new IllegalArgumentException("无法读取此音频，请检查文件是否完整且格式正确");
            }
            return parse(mapper.readTree(bytes));
        } catch (TimeoutException failure) {
            throw new IllegalStateException("读取有声书资料超时", failure);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("读取有声书资料已中断", failure);
        } catch (IOException | ExecutionException failure) {
            throw new IllegalStateException("无法读取有声书分析结果", failure);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private static Result parse(JsonNode data) {
        JsonNode stream = data.path("streams").path(0);
        if (!"audio".equals(stream.path("codec_type").asText())) {
            throw new IllegalArgumentException("文件中没有可播放的音轨");
        }
        JsonNode format = data.path("format");
        Map<String, String> tags = new HashMap<>();
        readTags(stream.path("tags"), tags);
        readTags(format.path("tags"), tags);
        Long duration = millis(format.path("duration"));
        if (duration == null) duration = millis(stream.path("duration"));

        var chapters = new ArrayList<Chapter>();
        for (JsonNode entry : data.path("chapters")) {
            Long start = millis(entry.path("start_time"));
            Long end = millis(entry.path("end_time"));
            if (start == null || end != null && end <= start || duration != null && start >= duration) continue;
            if (duration != null && end != null && end > duration) end = duration;
            var chapterTags = new HashMap<String, String>();
            readTags(entry.path("tags"), chapterTags);
            String title = chapterTags.getOrDefault("title", "第 " + (chapters.size() + 1) + " 章");
            chapters.add(new Chapter(title, start, end));
        }
        var metadata = new Metadata(tags.get("artist"), firstTag(tags, "album_artist", "albumartist", "album artist"),
                tags.get("album"), firstTag(tags, "author", "writer"),
                firstTag(tags, "narrator", "read_by", "read by", "readby"),
                firstTag(tags, "description", "synopsis", "comment"));
        return new Result(tags.get("title"), metadata, duration, number(tags.get("disc")), number(tags.get("track")), chapters);
    }

    private static void readTags(JsonNode tags, Map<String, String> values) {
        tags.fields().forEachRemaining(entry -> {
            String text = entry.getValue().asText("").strip();
            if (!text.isBlank()) {
                values.put(entry.getKey().toLowerCase(Locale.ROOT),
                        text.substring(0, Math.min(MAX_TAG_LENGTH, text.length())));
            }
        });
    }

    private static String firstTag(Map<String, String> tags, String... keys) {
        for (String key : keys) {
            if (tags.containsKey(key)) return tags.get(key);
        }
        return null;
    }

    private static Long millis(JsonNode value) {
        try {
            BigDecimal seconds = new BigDecimal(value.asText());
            return seconds.signum() < 0 ? null : seconds.movePointRight(3).setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException | NumberFormatException failure) {
            return null;
        }
    }

    private static Integer number(String value) {
        if (value == null) return null;
        String number = value.split("/", 2)[0].strip();
        try {
            int parsed = Integer.parseInt(number);
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException failure) {
            return null;
        }
    }
}
