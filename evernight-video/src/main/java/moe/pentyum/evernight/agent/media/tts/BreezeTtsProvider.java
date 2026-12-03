package moe.pentyum.evernight.agent.media.tts;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/** Breeze-TTS 2 WebUI 的参考音频克隆接口。 */
public final class BreezeTtsProvider implements TtsProvider {
    @Override public boolean ownsPreset(String preset) { return preset.startsWith(LocalVoices.BREEZE); }
    @Override public int detectionOrder() { return 10; }

    private final TtsConfig props;
    private final JsonMapper json;
    private final LocalVoices voices;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();
    public BreezeTtsProvider(TtsConfig props, JsonMapper json, LocalVoices voices) {
        this.props = props; this.json = json; this.voices = voices;
    }
    public String id() { return BREEZE_TTS; }
    private GradioClient client(String endpoint) { return new GradioClient(endpoint == null || endpoint.isBlank() ? props.ttsUrl() : endpoint, http, json); }
    public Info detect(String endpoint) {
        GradioClient client = client(endpoint);
        try {
            JsonNode cfg = client.config();
            boolean marked = false;
            for (JsonNode c : cfg.path("components")) {
                if (c.path("props").path("value").asString("").toLowerCase(Locale.ROOT).matches("(?s).*breeze[ -]?tts.*")) marked = true;
            }
            if (!marked) return null;
            String api = cloneApi(cfg);
            return new Info(client.base(), true, "Breeze-TTS", cfg.path("version").asString(""), api != null,
                    api == null ? List.of() : voices.presets(id()), api == null ? "Breeze-TTS WebUI 缺少参考音频克隆接口" : null, null, id());
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); return null; }
        catch (IOException | IllegalArgumentException e) { return null; }
    }
    private static String cloneApi(JsonNode cfg) {
        for (JsonNode d : cfg.path("dependencies")) {
            if (d.path("inputs").size() != 4 || d.path("outputs").isEmpty()) continue;
            String[] types = {"audio", "textbox", "textbox", "number"};
            boolean matches = true;
            for (int i = 0; i < types.length; i++) {
                String type = "";
                for (JsonNode c : cfg.path("components")) if (c.path("id").asInt(-1) == d.path("inputs").path(i).asInt(-2)) type = c.path("type").asString("");
                if (!types[i].equals(type)) matches = false;
            }
            if (matches && d.path("api_name").isString()) return d.path("api_name").asString();
        }
        return null;
    }
    public Info probe(String endpoint) {
        Info info = detect(endpoint);
        return info != null ? info : new Info(client(endpoint).base(), false, "Breeze-TTS", "", false, List.of(), "未连接到支持参考音频的 Breeze-TTS WebUI", null, id());
    }
    public synchronized byte[] synthesize(Request request) throws IOException, InterruptedException {
        LocalVoices.Asset asset = voices.asset(request.preset());
        if (asset.voice().referenceText().isBlank()) throw new TtsException(400, "Breeze-TTS 需要参考文本，请在本地音色管理中补齐");
        GradioClient client = client(request.endpoint());
        String api = cloneApi(client.config());
        if (api == null) throw new IOException("Breeze-TTS WebUI 缺少参考音频克隆接口");
        JsonNode file = client.upload(asset.bytes(), "reference." + asset.voice().extension());
        JsonNode result = client.run(api, json.createArrayNode().add(file).add(asset.voice().referenceText()).add(request.text()).add(42));
        return PcmTempo.stretch(client.downloadAudio(result.path(0), props.ffmpeg()), request.durationFactor());
    }
    public Object voiceLock(Request request) { return voices; }
    public String cacheIdentity(Request request) {
        return id() + "\u0001" + client(request.endpoint()).base() + "\u0001" + voices.cacheIdentity(request.preset()) + TtsProvider.languageSuffix(request);
    }
}
