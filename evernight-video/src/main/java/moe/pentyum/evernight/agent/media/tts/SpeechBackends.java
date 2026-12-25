package moe.pentyum.evernight.agent.media.tts;

import java.io.IOException;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/** Gradio and cloud synthesis services, sharing their voice stores and credential source. */
public final class SpeechBackends {
    private final java.util.Map<String, TtsProvider> providers;
    public final TtsDetector gradio;
    public final VoiceLibrary voices;
    public final LocalVoices audio;
    public final QwenVoices qwenVoices;
    public final VolcengineCredentials credentials;
    public final VolcengineSpeakerCatalog catalog;
    public final VolcengineEndpoints volcengineEndpoints;
    public final VolcengineKeyVerifier verifier;
    public final IndexTtsProvider index;
    public final CosyVoiceTtsProvider cosy;
    public final BreezeTtsProvider breeze;
    public final QwenTtsProvider qwen;
    public final VolcengineTtsProvider volcengine;

    public SpeechBackends(TtsConfig config, JsonMapper json, VolcengineVoices voices, String key) throws IOException {
        audio = new LocalVoices(config, json);
        qwenVoices = new QwenVoices(config, json);
        credentials = new VolcengineCredentials(config, key);
        catalog = new VolcengineSpeakerCatalog(config, voices);
        volcengineEndpoints = new VolcengineEndpoints(config, json, credentials, catalog);
        verifier = new VolcengineKeyVerifier(volcengineEndpoints);
        index = new IndexTtsProvider(config, json, audio);
        cosy = new CosyVoiceTtsProvider(config, json, audio);
        breeze = new BreezeTtsProvider(config, json, audio);
        qwen = new QwenTtsProvider(config, qwenVoices, json);
        volcengine = new VolcengineTtsProvider(volcengineEndpoints, json);
        var remote = List.<TtsProvider>of(index, cosy, breeze, qwen);
        gradio = new TtsDetector(remote);
        providers = TtsDetector.index(java.util.stream.Stream.concat(remote.stream(),
                java.util.stream.Stream.of(volcengine)).toList());
        this.voices = new VoiceLibrary(audio, qwenVoices, qwen);
    }

    public TtsProvider provider(String id) {
        var selected = providers.get(id);
        if (selected == null) throw new TtsException(400, "未知的配音引擎");
        return selected;
    }
}
