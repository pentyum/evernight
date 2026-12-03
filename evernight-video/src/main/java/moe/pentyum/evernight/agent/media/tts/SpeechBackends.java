package moe.pentyum.evernight.agent.media.tts;

import java.io.IOException;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/** Gradio and cloud synthesis services, sharing their voice stores and credential source. */
public final class SpeechBackends {
    public final TtsDetector gradio;
    public final VoiceLibrary voices;
    public final LocalVoices audio;
    public final QwenVoices qwenVoices;
    public final VolcengineCredentials credentials;
    public final VolcengineSpeakerCatalog catalog;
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
        verifier = new VolcengineKeyVerifier(credentials, catalog);
        index = new IndexTtsProvider(config, json, audio);
        cosy = new CosyVoiceTtsProvider(config, json, audio);
        breeze = new BreezeTtsProvider(config, json, audio);
        qwen = new QwenTtsProvider(config, qwenVoices, json);
        gradio = new TtsDetector(List.of(index, cosy, breeze, qwen));
        this.voices = new VoiceLibrary(audio, qwenVoices, qwen);
        volcengine = new VolcengineTtsProvider(credentials, catalog, json);
    }

    public TtsProvider provider(String id) {
        return switch (id) {
            case TtsProvider.INDEX_TTS -> index;
            case TtsProvider.COSYVOICE -> cosy;
            case TtsProvider.BREEZE_TTS -> breeze;
            case TtsProvider.QWEN3_TTS -> qwen;
            case TtsProvider.VOLCENGINE -> volcengine;
            default -> throw new TtsException(400, "未知的配音引擎");
        };
    }
}
