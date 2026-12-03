package moe.pentyum.evernight.agent.media.tts;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 火山引擎豆包语音 V3 单向 HTTP 流。鉴权与目标地址均由视频服务器持有。 */
public final class VolcengineTtsProvider implements TtsProvider {
    static final String PREFIX = "volcengine:";
    static final String MODEL = "doubao-seed-tts-3.0";
    static final String HOST = "voice.cn-beijing.volces.com";
    private static final URI ENDPOINT = URI.create("https://" + HOST + "/api/v3/text-to-speech/");
    private static final int RATE = 24_000;

    private final URI endpoint;
    private final VolcengineCredentials keys;
    private final VolcengineSpeakerCatalog catalog;
    private final JsonMapper json;

    public VolcengineTtsProvider(VolcengineCredentials keys, VolcengineSpeakerCatalog catalog, JsonMapper json) {
        this(ENDPOINT, keys, catalog, json);
    }

    VolcengineTtsProvider(URI endpoint, VolcengineCredentials keys, VolcengineSpeakerCatalog catalog, JsonMapper json) {
        this.endpoint = endpoint;
        this.keys = keys;
        this.catalog = catalog;
        this.json = json;
    }

    @Override public String id() { return VOLCENGINE; }
    @Override public boolean ownsPreset(String preset) { return preset.startsWith(PREFIX); }

    @Override
    public Info probe(String ignored) {
        var voices = catalog.presets();
        String error = keys.active().isEmpty() ? "请先配置火山引擎 API Key"
                : voices.isEmpty() ? "请在视频服务器配置火山引擎音色" : null;
        Map<String, String> labels = new LinkedHashMap<>();
        Map<String, String> languages = new LinkedHashMap<>();
        if (error == null) catalog.visiblePresets().forEach((preset, voice) -> {
            labels.put(preset, voice.name());
            languages.put(preset, voice.languageCode());
        });
        return new Info(endpoint.toString(), error == null, TtsProvider.displayName(id()), MODEL, error == null,
                List.copyOf(labels.keySet()), error, null, id(), labels, languages);
    }

    private VolcengineVoices.Voice voice(String preset) {
        var voice = catalog.presets().get(preset);
        if (voice == null) throw new TtsException(400, "请选择当前目录中的火山引擎 3.0 音色：" + preset);
        return voice;
    }

    private static double speed(Request request) {
        double value = 1 / request.durationFactor();
        if (!Double.isFinite(value) || value < 0.5 || value > 2)
            throw new TtsException(400, "火山引擎语速倍率须在 0.5 到 2.0 之间");
        return value;
    }

    static URI voiceUri(URI base, String id, String operation) {
        String segment = java.net.URLEncoder.encode(id, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
        return URI.create(base + segment + "/" + operation);
    }

    @Override
    public String cacheIdentity(Request request) {
        voice(request.preset());
        return TtsProvider.super.cacheIdentity(request) + "\u0001" + MODEL + "\u0001" + speed(request);
    }

    @Override
    public byte[] synthesize(Request request) throws IOException, InterruptedException {
        var voice = voice(request.preset());
        String apiKey = VolcengineCredentials.checked(keys.active());
        byte[] body = json.writeValueAsBytes(Map.of("text",request.text(), "model_id",MODEL,
                "language_code",request.english() ? "en" : "zh", "enable_subtitle",true,
                "output_format",Map.of("format","pcm","sample_rate",RATE),
                "voice_settings",Map.of("speed",speed(request))));
        HttpURLConnection conn = (HttpURLConnection) voiceUri(endpoint, voice.id(), "streaming").toURL().openConnection();
        try {
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(180_000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("X-Api-Key", apiKey);
            conn.setRequestProperty("X-Request-Id", UUID.randomUUID().toString());
            try (var out = conn.getOutputStream()) { out.write(body); }
            int status = conn.getResponseCode();
            String logId = conn.getHeaderField("X-Request-Id");
            if (logId == null) logId = conn.getHeaderField("X-Tt-Logid");
            String trace = logId == null ? "" : "（Log ID: " + logId.replace(apiKey, "***") + "）";
            if (status != 200) {
                String detail = "";
                try (var error = conn.getErrorStream()) {
                    if (error != null) detail = errorDetail(json.readTree(error.readNBytes(4096)), apiKey);
                } catch (JacksonException ignored) { /* Non-JSON replies still carry the HTTP status. */ }
                throw new IOException("火山引擎 HTTP " + status + detail + trace);
            }
            try (InputStream response = conn.getInputStream()) {
                return readAudio(response, apiKey);
            } catch (IOException e) {
                throw new IOException(e.getMessage() + trace, e);
            }
        } finally {
            conn.disconnect();
        }
    }

    private static String errorDetail(JsonNode frame, String key) {
        if (frame == null) return "";
        JsonNode error = frame.path("error");
        String detail = (error.path("code").asString("") + " " + error.path("message").asString("")).strip().replace(key, "***");
        return detail.isEmpty() ? "" : " · " + detail.substring(0, Math.min(detail.length(), 400));
    }

    private byte[] readAudio(InputStream input, String apiKey) throws IOException, InterruptedException {
        var pcm = new ByteArrayOutputStream();
        var words = new ArrayList<SpeechTimeline.Word>();
        boolean ready = false;
        try (var frames = json.readerFor(JsonNode.class).<JsonNode>readValues(input)) {
            while (frames.hasNextValue()) {
                if (Thread.interrupted()) throw new InterruptedException();
                JsonNode frame = frames.nextValue();
                String event = frame.path("event").asString("");
                if ("error".equals(event)) throw new IOException("火山引擎合成失败" + errorDetail(frame, apiKey));
                if (!ready && !"ready".equals(event)) throw new IOException("火山引擎未确认会话就绪");
                switch (event) {
                    case "ready" -> ready = true;
                    case "alignment" -> SpeechTimeline.collect(words, frame);
                    case "audio" -> {
                        if (!frame.path("audio").isString()) throw new IOException("火山引擎响应缺少音频片段");
                        byte[] chunk = Base64.getDecoder().decode(frame.path("audio").asString());
                        if (chunk.length > 64 * 1024 * 1024 - pcm.size()) throw new IOException("单段配音超过 64 MiB");
                        pcm.writeBytes(chunk);
                    }
                    case "final" -> {
                        if (!frame.path("is_final").asBoolean(false) || !"TTS_STREAM_FINAL_REASON_CLOSED".equals(frame.path("reason").asString("")))
                            throw new IOException("火山引擎未正常结束合成会话");
                        if (pcm.size() == 0 || pcm.size() % 2 != 0) throw new IOException("火山引擎返回空音频或不完整的 PCM 采样");
                        return SpeechTimeline.wav(pcm.toByteArray(), RATE, words, json);
                    }
                    default -> throw new IOException("火山引擎返回了未知事件");
                }
            }
        } catch (JacksonException | IllegalArgumentException e) {
            throw new IOException("火山引擎返回了无法解析的音频数据流");
        }
        throw new IOException("火山引擎音频流提前结束，缺少成功结束帧");
    }
}
