package moe.pentyum.evernight.agent.media;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import moe.pentyum.evernight.agent.media.tts.*;
import tools.jackson.databind.json.JsonMapper;

/** Batch input contains already prepared speech and local output paths supplied by the renderer. */
final class SpeechManifest {
    record Line(String text, Path output, String language) {}
    static void render(String engine, String preset, String endpoint, double speed, Path manifest) throws Exception {
        if (!Double.isFinite(speed) || speed < 0.5 || speed > 2) throw new IllegalArgumentException("Invalid speech speed");
        String directory = System.getenv("EVERNIGHT_TTS_DIRECTORY");
        if (directory == null || directory.isBlank()) throw new IllegalArgumentException("Missing EVERNIGHT_TTS_DIRECTORY");
        var config = new TtsConfig.Paths(endpoint, directory, Path.of(directory, ".cache").toString(), "ffmpeg");
        var json = JsonMapper.builder().build();
        var backends = new SpeechBackends(config, json, new VolcengineVoices(List.of()),
                System.getenv().getOrDefault("VOLCENGINE_TTS_API_KEY", ""));
        var provider = backends.provider(engine);
        for (Line line : json.readValue(Files.readString(manifest), Line[].class)) {
            var request = new TtsProvider.Request(endpoint, preset, line.text(), 1.0/speed, "narrator",
                    line.language() == null ? "zh-CN" : line.language());
            byte[] audio = provider.synthesize(request);
            writePcm(audio, config.ffmpeg(), line.output());
        }
    }

    static void writePcm(byte[] audio, String ffmpeg, Path output) throws Exception {
        Wav.decode(audio);
        Path directory = output.toAbsolutePath().getParent();
        Path raw = Files.createTempFile(directory, ".speech-", ".wav");
        try {
            Files.write(raw, audio);
            Path normalized = Files.createTempFile(directory, ".speech-44100-", ".wav");
            try {
                // ICMT holds the provider's word times in seconds, independent of sample rate.
                var process = new ProcessBuilder(ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                        "-i", raw.toString(), "-map_metadata", "0", "-ac", "1", "-ar", "44100", "-c:a", "pcm_s16le",
                        normalized.toString()).inheritIO().start();
                try { if (process.waitFor()!=0) throw new IOException("无法转换配音音频"); }
                finally { if (process.isAlive()) process.destroyForcibly(); }
                // A cache watcher should only ever see the complete WAV and its metadata.
                Files.move(normalized, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(normalized); }
        } finally { Files.deleteIfExists(raw); }
    }
}
