package moe.pentyum.evernight.agent.media.tts;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** IndexTTS 实现：Gradio 客户端、串行会话、失败重试和法官情感控制。 */
public final class IndexTtsProvider implements TtsProvider {
    private static final Logger log = LoggerFactory.getLogger(IndexTtsProvider.class);
    private final TtsConfig props;
    private final JsonMapper json;
    private final LocalVoices voices;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    /** 每个地址一个会话；合成请求串行进入 Gradio 队列。 */
    private final Map<String, IndexTtsClient> clients = new HashMap<>();

    public IndexTtsProvider(TtsConfig props, JsonMapper json) {
        this(props, json, new LocalVoices(props, json));
    }

    public IndexTtsProvider(TtsConfig props, JsonMapper json, LocalVoices voices) {
        this.props = props;
        this.json = json;
        this.voices = voices;
    }

    @Override
    public String id() {
        return INDEX_TTS;
    }

    @Override
    public Info probe(String endpoint) {
        Info info = new IndexTtsClient(endpoint(endpoint), http, json).probe();
        if (!info.ok() || !info.compatible()) return info;
        var presets = new java.util.ArrayList<>(info.presets());
        presets.addAll(voices.presets(id()));
        return new Info(info.url(), info.ok(), info.title(), info.version(), info.compatible(), presets, info.error(), info.language(), info.provider());
    }

    /** 法官固定为平静；玩家沿用预设的情感参数。 */
    static final Map<String, Object> CALM_EMOTION = Map.ofEntries(
            Map.entry("情感控制方式", "使用情感向量控制"),
            Map.entry("喜", 0.0), Map.entry("怒", 0.0), Map.entry("哀", 0.0), Map.entry("惧", 0.0),
            Map.entry("厌恶", 0.0), Map.entry("低落", 0.0), Map.entry("惊喜", 0.0), Map.entry("平静", 1.0),
            Map.entry("情感随机采样", false));

    @Override
    public byte[] synthesize(Request request) throws InterruptedException {
        String base = endpoint(request.endpoint());
        boolean calm = !props.calmVoiceTag(request.voice()).isEmpty();
        Exception last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                byte[] wav;
                synchronized (this) {
                    IndexTtsClient client = clients.computeIfAbsent(base, u -> new IndexTtsClient(u, http, json));
                    try {
                        if (request.preset().startsWith(LocalVoices.INDEX)) {
                            LocalVoices.Asset asset = voices.asset(request.preset());
                            wav = client.synthesizeReference(asset.bytes(), "reference." + asset.voice().extension(), request.text(),
                                    request.durationFactor(), calm ? CALM_EMOTION : Map.of(), request.language());
                        } else {
                            wav = client.synthesize(request.preset(), request.text(), request.durationFactor(),
                                    calm ? CALM_EMOTION : Map.of(), request.language());
                        }
                    } catch (IOException e) {
                        clients.remove(base); // 会话可能坏了，下次重建
                        throw e;
                    }
                }
                Wav.decode(wav); // 非 WAV 的响应同样按原有策略重试
                return wav;
            } catch (IOException | IllegalArgumentException e) {
                last = e;
                log.warn("TTS 第 {} 次失败（{}）：{}", attempt, request.preset(), e.getMessage());
                Thread.sleep(1000L * attempt);
            }
        }
        throw new TtsException(502, "配音失败（" + request.preset() + "）：" + TtsException.message(last));
    }

    @Override
    public String cacheIdentity(Request request) {
        String tag = props.calmVoiceTag(request.voice());
        String suffix = (tag.isEmpty() ? "" : "\u0001" + tag) + TtsProvider.languageSuffix(request);
        if (request.preset().startsWith(LocalVoices.INDEX)) {
            return id() + "\u0001" + GradioClient.normalize(endpoint(request.endpoint()))
                    + "\u0001" + voices.cacheIdentity(request.preset()) + suffix;
        }
        return request.preset() + suffix;
    }

    @Override public Object voiceLock(Request request) { return request.preset().startsWith(LocalVoices.INDEX) ? voices : this; }

    private String endpoint(String value) {
        return value == null || value.isBlank() ? props.ttsUrl() : value.strip();
    }
}
