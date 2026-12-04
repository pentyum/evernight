package moe.pentyum.evernight.agent.media;

import java.nio.file.*;
import java.io.IOException;
import java.util.Arrays;

/** Shell-free CLI for renderers outside the JVM. */
public final class MediaTool {
    private MediaTool() {}
    public static void main(String[] args) throws Exception {
        if (args.length >= 3 && args[0].equals("narrate")) {
            new MeloSpeech(Path.of(args[1])).render(Arrays.asList(args).subList(2,args.length));
        } else if (args.length == 6 && args[0].equals("tts-manifest")) {
            SpeechManifest.render(args[1], args[2], args[3], Double.parseDouble(args[4]), Path.of(args[5]));
        } else if (args.length == 3 && args[0].equals("speech-cues")) {
            Path script = Files.createTempFile("evernight-speech-timeline-", ".cjs");
            try (var in = MediaTool.class.getResourceAsStream("/static/evernight-video/speech-timeline.js")) {
                if (in == null) throw new IOException("Missing speech timeline resource");
                Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
                var process = new ProcessBuilder("node", script.toString(), args[1], args[2]).inheritIO().start();
                try { if (process.waitFor() != 0) throw new IOException("Speech cue alignment failed"); }
                finally { if (process.isAlive()) process.destroyForcibly(); }
            } finally { Files.deleteIfExists(script); }
        } else if (args.length == 5 && args[0].equals("mux")) {
            ReplayEncoder.joinNarratedScenes("ffmpeg",Path.of(args[1]),Path.of(args[2]),Integer.parseInt(args[3]),
                    Path.of(args[4]),()->true);
        } else throw new IllegalArgumentException("Expected narrate, tts-manifest, speech-cues or mux");
    }
}
