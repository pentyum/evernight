package moe.pentyum.evernight.agent.media.tts;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** CosyVoice 官方 WebUI：读取预训练音色，长台词按请求上限分句合成后拼接。 */
public final class CosyVoiceTtsProvider implements TtsProvider {
    @Override public boolean ownsPreset(String preset) { return preset.startsWith(PREFIX) || preset.startsWith(LocalVoices.COSY); }
    @Override public int detectionOrder() { return 20; }

    public static final String PREFIX = "cosyvoice:";
    static final int MAX_TEXT_LENGTH = 199;
    private static final String MODE = "预训练音色";
    private final TtsConfig props;
    private final JsonMapper json;
    private final LocalVoices voices;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    public CosyVoiceTtsProvider(TtsConfig props, JsonMapper json) {
        this(props, json, new LocalVoices(props, json));
    }

    public CosyVoiceTtsProvider(TtsConfig props, JsonMapper json, LocalVoices voices) {
        this.props = props;
        this.json = json;
        this.voices = voices;
    }

    @Override public String id() { return COSYVOICE; }

    private GradioClient client(String endpoint) {
        return new GradioClient(endpoint == null || endpoint.isBlank() ? props.ttsUrl() : endpoint, http, json);
    }

    /** 按接口与推理模式识别，不依赖端口或默认的 Gradio 页面标题。 */
    public Info detect(String endpoint) {
        GradioClient client = client(endpoint);
        try {
            JsonNode cfg = client.config();
            boolean marked = cfg.path("title").asString("").toLowerCase(Locale.ROOT).contains("cosyvoice");
            for (JsonNode c : cfg.path("components")) {
                if (c.path("props").path("value").asString("").toLowerCase(Locale.ROOT).contains("cosyvoice")) marked = true;
            }
            List<String> presets;
            try { presets = presets(cfg); }
            catch (IOException e) {
                return marked ? new Info(client.base(), true, "CosyVoice", cfg.path("version").asString(""),
                        false, List.of(), e.getMessage(), null, id()) : null;
            }
            var available = new ArrayList<>(presets);
            available.addAll(voices.presets(id()));
            return new Info(client.base(), true, "CosyVoice", cfg.path("version").asString(""), true,
                    available, null, null, id());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Info(client.base(), false, "CosyVoice", "", false, List.of(), "检测已中断", null, id());
        } catch (Exception e) {
            return new Info(client.base(), false, "配音服务器", "", false, List.of(), TtsException.message(e), null, id());
        }
    }

    @Override public Info probe(String endpoint) {
        Info detected = detect(endpoint);
        return detected != null ? detected : new Info(client(endpoint).base(), true, "配音服务器", "", false,
                List.of(), "这个地址不是支持预训练音色的 CosyVoice WebUI", null, id());
    }

    private static List<String> presets(JsonNode cfg) throws IOException {
        JsonNode dependency = GradioClient.dependency(cfg, "generate_audio");
        JsonNode inputs = dependency.path("inputs");
        String[] types = {"textbox", "radio", "dropdown", "textbox", "audio", "audio", "textbox", "number", "radio", "number"};
        if (inputs.size() != types.length || dependency.path("outputs").size() != 1)
            throw new IOException("CosyVoice generate_audio 接口不兼容，请使用支持预训练音色的官方 WebUI");
        JsonNode mode = null, speaker = null;
        for (int i = 0; i < types.length; i++) {
            JsonNode component = null;
            for (JsonNode c : cfg.path("components")) {
                if (c.path("id").asInt(-1) == inputs.path(i).asInt(-2)) { component = c; break; }
            }
            if (component == null || !types[i].equals(component.path("type").asString()))
                throw new IOException("CosyVoice generate_audio 输入组件不兼容");
            if (i == 1) mode = component;
            if (i == 2) speaker = component;
        }
        if (!choices(mode).contains(MODE)) throw new IOException("CosyVoice WebUI 缺少「预训练音色」推理模式");
        return choices(speaker).stream().filter(s -> !s.isBlank()).map(s -> PREFIX + s).distinct().toList();
    }

    private static List<String> choices(JsonNode component) {
        List<String> result = new ArrayList<>();
        for (JsonNode choice : component.path("props").path("choices")) {
            String value = choice.isArray() ? choice.path(1).asString("") : choice.asString("");
            result.add(value);
        }
        return result;
    }

    @Override public synchronized byte[] synthesize(Request request) throws IOException, InterruptedException {
        boolean local = request.preset() != null && request.preset().startsWith(LocalVoices.COSY);
        if (request.preset() == null || !local && !request.preset().startsWith(PREFIX))
            throw new TtsException(400, "无效的 CosyVoice 音色");
        if (request.text() == null || request.text().isBlank()) throw new TtsException(400, "没有可朗读的文字");
        GradioClient client = client(request.endpoint());
        LocalVoices.Asset asset = local ? voices.asset(request.preset()) : null;
        if (local && asset.voice().referenceText().isBlank()) throw new TtsException(400, "CosyVoice 本地音频需要参考文本，请在本地音色管理中补齐");
        List<String> remote = local ? presets(client.config()) : List.of(); // 本地音色不要求远端有同名预设。
        if (!local && !presets(client.config()).contains(request.preset()))
            throw new TtsException(400, "CosyVoice 预训练音色不存在：" + request.preset().substring(PREFIX.length()));
        List<String> parts = splitText(request.text());
        List<Wav.Clip> clips = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            // 每段独立会话，避免流式 Audio 组件复用上次的播放列表；下载完这一段再开始下一段。
            GradioClient chunk = i == 0 ? client : client(request.endpoint());
            // 页面保存的是时长系数；CosyVoice 的 speed 越大越快，取倒数以保持与其他后端一致。
            var args = json.createArrayNode().add(parts.get(i)).add(local ? "3s极速复刻" : MODE)
                    .add(local ? remote.isEmpty() ? "" : remote.getFirst().substring(PREFIX.length()) : request.preset().substring(PREFIX.length()))
                    .add(local ? asset.voice().referenceText() : "");
            if (local) args.add(chunk.upload(asset.bytes(), "reference." + asset.voice().extension())); else args.addNull();
            args.addNull().add("").add(0).add(false).add(1 / request.durationFactor());
            try {
                JsonNode result = chunk.run("generate_audio", args);
                // 官方 WebUI 的输出组件启用了 streaming，非流式推理也可能返回 HLS。
                byte[] wav = chunk.downloadAudio(result.path(0), props.ffmpeg());
                if (parts.size() == 1) return wav;
                clips.add(Wav.decode(wav));
            } catch (IOException | IllegalArgumentException e) {
                throw new IOException("CosyVoice 第 " + (i + 1) + "/" + parts.size() + " 段合成失败：" + e.getMessage(), e);
            }
        }
        int rate = clips.getFirst().sampleRate();
        long count = 0;
        for (Wav.Clip clip : clips) {
            if (clip.sampleRate() != rate) throw new IOException("CosyVoice 分句音频采样率不一致，请重试");
            count += clip.samples().length;
        }
        if (count > (Integer.MAX_VALUE - 44) / 2) throw new IOException("CosyVoice 合成音频过长");
        short[] samples = new short[(int) count];
        int offset = 0;
        for (Wav.Clip clip : clips) {
            System.arraycopy(clip.samples(), 0, samples, offset, clip.samples().length);
            offset += clip.samples().length;
        }
        return PcmTempo.encode(samples, rate);
    }

    /** 只约束 CosyVoice 的请求；保留文字与标点，超长无标点句按词间空格或安全字符边界切开。 */
    static List<String> splitText(String text) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        while (text.length() - start > MAX_TEXT_LENGTH) {
            int limit = start + MAX_TEXT_LENGTH;
            if (Character.isHighSurrogate(text.charAt(limit - 1)) && Character.isLowSurrogate(text.charAt(limit))) limit--;
            int end = boundary(text, start, limit, true);
            if (end < 0) end = boundary(text, start, limit, false);
            if (end < 0) end = limit;
            // 将紧跟句末的引号、括号和空白留在同一段内，但不超过请求上限。
            while (end < limit && (Character.isWhitespace(text.charAt(end)) || "\"'”’）)]】」』".indexOf(text.charAt(end)) >= 0)) end++;
            String part = text.substring(start, end);
            if (!part.isBlank()) parts.add(part);
            start = end;
        }
        String rest = text.substring(start);
        if (!rest.isBlank()) parts.add(rest);
        return parts;
    }

    private static int boundary(String text, int start, int limit, boolean sentence) {
        for (int i = limit - 1; i >= start; i--) {
            char c = text.charAt(i);
            boolean stop = sentence ? "。！？!?；;\n".indexOf(c) >= 0
                    || c == '.' && (i + 1 == text.length() || Character.isWhitespace(text.charAt(i + 1))
                    || "\"'”’）)]】」』".indexOf(text.charAt(i + 1)) >= 0)
                    : "，,、".indexOf(c) >= 0 || Character.isWhitespace(c);
            if (stop) return i + 1;
        }
        return -1;
    }

    @Override public String cacheIdentity(Request request) {
        return id() + "\u0001" + client(request.endpoint()).base() + "\u0001" + request.preset() + TtsProvider.languageSuffix(request)
                + (request.preset().startsWith(LocalVoices.COSY) ? "\u0001" + voices.cacheIdentity(request.preset()) : "")
                + (request.text() != null && request.text().length() > MAX_TEXT_LENGTH ? "\u0001split199-v1" : "");
    }

    @Override public Object voiceLock(Request request) { return request.preset().startsWith(LocalVoices.COSY) ? voices : this; }
}
