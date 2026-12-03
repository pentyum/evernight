package moe.pentyum.evernight.agent.media.tts;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import moe.pentyum.evernight.agent.media.MeloSpeech;

/** Select the shared offline backend with the endpoint melo:local. */
public final class MeloTtsProvider implements TtsProvider {
    private final MeloSpeech speech;
    public MeloTtsProvider(String home) { speech = new MeloSpeech(Path.of(home)); }
    @Override public String id() { return "melo"; }
    @Override public boolean ownsPreset(String preset) { return "melo:default".equals(preset); }
    @Override public Info detect(String endpoint) { return "melo:local".equals(endpoint) ? probe(endpoint) : null; }
    @Override public int detectionOrder() { return 0; }
    @Override public Info probe(String endpoint) {
        boolean ready = speech.available();
        return new Info("melo:local",ready,"MeloTTS","",ready,List.of("melo:default"),
                ready?null:"请检查 MeloTTS 目录 下的模型及 Python 运行环境","中文 / English",id());
    }
    @Override public byte[] synthesize(Request request) throws IOException, InterruptedException {
        return speech.synthesize(new MeloSpeech.Request(request.text(),1.0/request.durationFactor()));
    }
}
