package moe.pentyum.evernight.agent.media;

import java.nio.file.Path;
import java.util.Arrays;

/** Shell-free CLI for renderers outside the JVM. */
public final class MediaTool {
    private MediaTool() {}
    public static void main(String[] args) throws Exception {
        if (args.length >= 3 && args[0].equals("narrate")) {
            new MeloSpeech(Path.of(args[1])).render(Arrays.asList(args).subList(2,args.length));
        } else if (args.length == 5 && args[0].equals("mux")) {
            ReplayEncoder.joinNarratedScenes("ffmpeg",Path.of(args[1]),Path.of(args[2]),Integer.parseInt(args[3]),
                    Path.of(args[4]),()->true);
        } else throw new IllegalArgumentException("Expected narrate HOME [voice args] or mux PLAYLIST PCM SAMPLE_RATE MP4");
    }
}
