package moe.pentyum.evernight.agent.media;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Assemble pre-rendered scenes into an MP4. Game-specific renderers own each frame and its timing. */
public final class ReplayEncoder {
    private ReplayEncoder() {}

    /** Both renderers write to a private partial path on the destination filesystem. */
    public static void publish(Path partial, Path movie) throws IOException {
        Files.move(partial, movie, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    public static String limitDuration(double seconds) {
        if (!Double.isFinite(seconds) || seconds <= 0) throw new IllegalArgumentException("Invalid video duration");
        return "setts=pts=PTS:dts=DTS:duration=min(DURATION\\,max(1\\,round("+seconds+"/TB)-PTS))";
    }

    public static void joinEmbeddedAudio(String ffmpeg, Path playlist, Path output, double seconds,
                                         BooleanSupplier running) throws IOException, InterruptedException {
        encode(ffmpeg, playlist, output, List.of("-copyts"), "0", List.of("-map","0:v:0","-map","0:a:0",
                "-c","copy","-bsf:v",limitDuration(seconds),"-avoid_negative_ts","disabled"), running);
    }

    public static void joinNarratedScenes(String ffmpeg, Path playlist, Path pcm, int sampleRate, Path output,
                                           BooleanSupplier running) throws IOException, InterruptedException {
        if (sampleRate <= 0) throw new IllegalArgumentException("Invalid PCM sample rate");
        encode(ffmpeg, playlist, output, List.of(), "1", List.of("-f","s16le","-ar",String.valueOf(sampleRate),
                "-ac","1","-i",pcm.toString(),"-map","0:v:0","-map","1:a:0","-c:v","copy","-c:a","aac",
                "-b:a","96k","-movflags","+faststart"), running);
    }

    private static void encode(String ffmpeg, Path playlist, Path output, List<String> inputOptions,
                               String safe, List<String> trackOptions, BooleanSupplier running)
            throws IOException, InterruptedException {
        var args = new ArrayList<>(List.of(ffmpeg, "-nostdin","-v","error","-y"));
        args.addAll(inputOptions);
        args.addAll(List.of("-f","concat","-safe",safe,"-i",playlist.toString()));
        args.addAll(trackOptions);
        args.addAll(List.of("-f","mp4",output.toString()));
        Path log = Files.createTempFile(output.toAbsolutePath().getParent(), ".encode-", ".log");
        try {
            var p = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                while (!p.waitFor(250, TimeUnit.MILLISECONDS))
                    if (!running.getAsBoolean()) throw new IOException("Video job cancelled");
                if (p.exitValue() != 0) {
                    try (var in=Files.newInputStream(log)) {
                        throw new IOException("FFmpeg: "+new String(in.readNBytes(4096), StandardCharsets.UTF_8));
                    }
                }
            } finally { if (p.isAlive()) { p.destroyForcibly(); p.waitFor(); } }
        } finally { Files.deleteIfExists(log); }
    }
}
