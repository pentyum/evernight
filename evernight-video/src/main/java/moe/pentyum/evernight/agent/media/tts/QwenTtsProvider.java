package moe.pentyum.evernight.agent.media.tts;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

/** 官方 Qwen3-TTS Base WebUI：保存克隆 PT，再加载 PT 合成；GPU 上的工作串行执行。 */
public final class QwenTtsProvider implements TtsProvider {
    @Override public boolean ownsPreset(String preset) { return preset.startsWith("qwen3:"); }
    @Override public int detectionOrder() { return 30; }

    private final TtsConfig props;
    private final QwenVoices voices;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    public QwenTtsProvider(TtsConfig props, QwenVoices voices, JsonMapper json) {
        this.props = props;
        this.voices = voices;
        this.json = json;
    }

    public String id() { return QWEN3_TTS; }

    private GradioClient client(String endpoint) {
        return new GradioClient(endpoint == null || endpoint.isBlank() ? props.ttsUrl() : endpoint, http, json);
    }

    /** 只读取配置，不触发模型推理；未知的 WebUI 不会被当作 IndexTTS 使用。 */
    public Info detect(String endpoint) {
        GradioClient client = client(endpoint);
        try {
            JsonNode cfg = client.config();
            boolean compatible = client.has("save_prompt") && client.has("load_prompt_and_gen");
            boolean qwen = compatible;
            for (JsonNode c : cfg.path("components")) {
                if (c.path("props").path("value").asString("").toLowerCase(Locale.ROOT).matches("(?s).*qwen3[ -]?tts.*")) qwen = true;
            }
            if (!qwen) return null;
            return new Info(client.base(), true, "Qwen3-TTS Base", cfg.path("version").asString(""), compatible,
                    voices.list().stream().map(QwenVoices.Voice::preset).toList(),
                    compatible ? null : "当前 Qwen3-TTS WebUI 不支持保存/加载克隆音色，请使用 Base 模型的官方 WebUI",
                    "Chinese / English", id());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Info(client.base(), false, "Qwen3-TTS", "", false, List.of(), "检测已中断", null, id());
        } catch (Exception e) {
            return new Info(client.base(), false, "配音服务器", "", false, List.of(), TtsException.message(e), null, id());
        }
    }

    public Info probe(String endpoint) {
        Info detected = detect(endpoint);
        return detected != null ? detected : new Info(client(endpoint).base(), true, "配音服务器", "", false,
                List.of(), "这个地址不是 Qwen3-TTS WebUI", null, id());
    }

    public synchronized QwenVoices.Voice cloneVoice(String endpoint, String name, byte[] reference, String extension,
                                                   String referenceText, boolean xVectorOnly) throws IOException, InterruptedException {
        QwenVoices.name(name);
        if (reference.length == 0 || reference.length > QwenVoices.MAX_BYTES) throw new TtsException(400, "参考音频需为 1 字节～32 MB");
        if (!List.of("wav", "mp3", "flac", "ogg", "m4a", "aac", "opus").contains(extension))
            throw new TtsException(400, "不支持的参考音频格式");
        String text = referenceText == null ? "" : referenceText.strip();
        if (!xVectorOnly && text.isEmpty()) throw new TtsException(400, "请填写参考音频对应的文本");
        if (text.length() > 2000) throw new TtsException(400, "参考文本最多 2000 字");
        if (voices.list().stream().anyMatch(v -> v.name().equals(name.strip()))) throw new TtsException(409, "音色名称已存在，请换一个名称");
        GradioClient client = client(endpoint);
        if (!client.has("save_prompt") || !client.has("load_prompt_and_gen")) {
            throw new TtsException(400, "请连接支持保存和加载克隆音色的 Qwen3-TTS Base WebUI");
        }
        JsonNode file = client.upload(reference, "reference." + extension);
        JsonNode result = client.run("save_prompt", json.createArrayNode().add(file).add(text).add(xVectorOnly));
        return voices.save(name, client.download(resultPath(result)), text, xVectorOnly, false);
    }

    public synchronized QwenVoices.Voice importVoice(String name, byte[] pt) { return voices.save(name, pt, "", false, false); }
    public synchronized void deleteVoice(String preset) { voices.delete(preset); }

    @Override
    public synchronized byte[] synthesize(Request request) throws IOException, InterruptedException {
        QwenVoices.Asset asset = voices.asset(request.preset());
        GradioClient client = client(request.endpoint());
        JsonNode file = client.upload(asset.bytes(), "voice.pt");
        String language = request.english() ? "English" : "Chinese";
        JsonNode result = client.run("load_prompt_and_gen", json.createArrayNode().add(file).add(request.text()).add(language));
        byte[] wav = PcmTempo.stretch(client.download(resultPath(result)), request.durationFactor());
        if (!client.has("align_timeline")) return wav;
        try {
            var audio = client.upload(wav, "speech.wav");
            var outputs = client.run("align_timeline", json.createArrayNode().add(audio).add(request.text()).add(language));
            return SpeechTimeline.fromAlignment(wav, outputs.path(0), json);
        } catch (IOException failure) {
            System.getLogger(QwenTtsProvider.class.getName()).log(System.Logger.Level.WARNING,
                    "Qwen3 对齐失败，保留已合成的音频，使用停顿估时", failure);
            return wav;
        }
    }

    private static String resultPath(JsonNode result) throws IOException {
        JsonNode file = result.path(0);
        String path = file.isString() ? file.asString("") : file.path("path").asString("");
        if (path.isBlank()) throw new IOException("Qwen3-TTS：" + result.path(1).asString("没有返回文件"));
        return path;
    }

    @Override
    public String cacheIdentity(Request request) {
        return id() + "\u0001" + GradioClient.normalize(request.endpoint() == null || request.endpoint().isBlank() ? props.ttsUrl() : request.endpoint())
                + "\u0001" + voices.get(request.preset()).digest() + TtsProvider.languageSuffix(request);
    }
}
