package moe.pentyum.evernight.agent.media;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import moe.pentyum.evernight.agent.media.tts.*;
import tools.jackson.databind.json.JsonMapper;

/** Batch input contains already prepared speech and local output paths supplied by the renderer. */
final class SpeechManifest {
    record Line(String text, Path output) {}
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
            var request = new TtsProvider.Request(endpoint, preset, line.text(), 1.0/speed, "narrator");
            byte[] audio = provider.synthesize(request);
            Wav.decode(audio);
            // Remote engines can return different sample rates. Emit the same PCM format as the offline engine.
            Path raw = Files.createTempFile(line.output().toAbsolutePath().getParent(), ".speech-", ".wav");
            try {
                Files.write(raw, audio);
                var process = new ProcessBuilder(config.ffmpeg(), "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                        "-i", raw.toString(), "-ac", "1", "-ar", "44100", "-c:a", "pcm_s16le", line.output().toString()).inheritIO().start();
                try { if (process.waitFor()!=0) throw new IOException("无法转换配音音频"); }
                finally { if (process.isAlive()) process.destroyForcibly(); }
            } finally { Files.deleteIfExists(raw); }
        }
    }
}
