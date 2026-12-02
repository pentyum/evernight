package moe.pentyum.evernight.agent.media;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Local zh/en MeloTTS. A manifest synthesizes every scene in one model session. */
public final class MeloSpeech implements SpeechSynthesizer<MeloSpeech.Request> {
    public record Request(String text, double speed) {}
    private final Path home;
    public MeloSpeech(Path home) { this.home = home.toAbsolutePath(); }

    private Path python() {
        return home.resolve(Files.exists(home.resolve("venv/Scripts/python.exe")) ? "venv/Scripts/python.exe" : "venv/bin/python");
    }
    public boolean available() {
        Path model = home.resolve("vits-melo-tts-zh_en");
        return Files.isExecutable(python()) && List.of("model.onnx","tokens.txt","lexicon.txt","phone.fst","date.fst","number.fst")
                .stream().allMatch(name -> Files.isRegularFile(model.resolve(name)));
    }

    public void render(List<String> arguments) throws IOException, InterruptedException {
        Path script = Files.createTempFile("agent-melo-", ".py");
        try {
            try (var in = Objects.requireNonNull(MeloSpeech.class.getResourceAsStream("/evernight-video/melo_tts.py"))) {
                Files.copy(in, script, StandardCopyOption.REPLACE_EXISTING);
            }
            var args = new ArrayList<>(List.of(python().toString(), script.toString()));
            args.addAll(arguments);
            var builder = new ProcessBuilder(args).inheritIO();
            builder.environment().put("AGENT_MELO_HOME", home.toString());
            var p = builder.start();
            try { if (p.waitFor() != 0) throw new IOException("MeloTTS synthesis failed"); }
            finally { if (p.isAlive()) p.destroyForcibly(); }
        } finally { Files.deleteIfExists(script); }
    }

    @Override public byte[] synthesize(Request request) throws IOException, InterruptedException {
        Path dir = Files.createTempDirectory("agent-voice-");
        Path text = dir.resolve("speech.txt"), audio = dir.resolve("speech.wav");
        try {
            Files.writeString(text, request.text());
            render(List.of(text.toString(), audio.toString(), "--speed", Double.toString(request.speed())));
            return Files.readAllBytes(audio);
        } finally {
            Files.deleteIfExists(audio);
            Files.deleteIfExists(text);
            Files.deleteIfExists(dir);
        }
    }
}
