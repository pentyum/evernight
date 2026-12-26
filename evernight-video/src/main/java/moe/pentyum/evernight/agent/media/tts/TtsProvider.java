package moe.pentyum.evernight.agent.media.tts;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.io.IOException;
import moe.pentyum.evernight.agent.media.SpeechSynthesizer;
import java.util.List;
import java.util.Map;

/**
 * 配音后端：负责探测、访问合成服务、会话与重试；返回可供渲染器使用的 WAV。
 * 文本朗读规则、语速范围、音频缓存及文件管理由调用项目处理。
 */
public interface TtsProvider extends SpeechSynthesizer<TtsProvider.Request> {
    String INDEX_TTS = "index-tts";
    String VOLCENGINE = "volcengine";
    String QWEN3_TTS = "qwen3-tts";
    String COSYVOICE = "cosyvoice";
    String BREEZE_TTS = "breeze-tts";

    /** 已保存的音色标识对应的配音实现；未分配音色时为 null。 */
    static String providerForPreset(String preset) {
        return TtsPresets.provider(preset);
    }

    static String displayName(String provider) {
        return TtsPresets.label(provider);
    }

    /** 后端标识，独立于音色预设名。 */
    String id();
    static String language(String value) {
        String code = value.strip().replace('_','-').toLowerCase(java.util.Locale.ROOT);
        if (code.equals("中文") || code.equals("zh") || code.startsWith("zh-")) return "zh-CN";
        if (code.equals("english") || code.equals("en") || code.startsWith("en-")) return "en";
        throw new IllegalArgumentException("不支持的配音语言：" + value);
    }

    /** Generic remote preset names belong to the fallback provider. */
    default boolean ownsPreset(String preset) { return TtsPresets.owns(id(), preset); }

    /** Return null when this endpoint does not speak the provider's protocol. */
    default Info detect(String endpoint) { return null; }

    default int detectionOrder() { return Integer.MAX_VALUE; }

    /** 本地参考音频的元数据在计算缓存键、合成与保存期间保持一致。 */
    default Object voiceLock(Request request) { return this; }

    static String presetName(String preset) {
        return TtsPresets.name(preset);
    }

    /**
     * endpoint 可为空，具体后端自行使用其默认地址或登录会话。
     *
     * @param language 台词的语言：英文回放的配音要让合成服务按英文朗读
     */
    record Request(String endpoint, String preset, String text, double durationFactor, String voice, String language) {
        public Request {
            language = language == null || language.isBlank() ? "zh-CN" : TtsProvider.language(language);
        }

        public Request(String endpoint, String preset, String text, double durationFactor, String voice) {
            this(endpoint, preset, text, durationFactor, voice, "zh-CN");
        }

        public boolean english() {
            return "en".equals(language);
        }
    }

    /**
     * 保留现有探测响应结构；没有版本或地址的后端可返回空字符串。
     *
     * @param language 合成接口里的语言选项（如「语言：中文 / English」）；没有这个选项时为 null（按台词自动识别）
     */
    record Info(String url, boolean ok, String title, String version, boolean compatible,
                List<String> presets, String error,
                @JsonInclude(JsonInclude.Include.NON_NULL) String language,
                @JsonInclude(JsonInclude.Include.NON_NULL) String provider,
                @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> presetLabels,
                @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> presetLanguages) {
        public Info(String url, boolean ok, String title, String version, boolean compatible,
                    List<String> presets, String error, String language, String provider) {
            this(url, ok, title, version, compatible, presets, error, language, provider, null, null);
        }
        public Info(String url, boolean ok, String title, String version, boolean compatible,
                    List<String> presets, String error, String language) {
            this(url, ok, title, version, compatible, presets, error, language, null);
        }
        public Info(String url, boolean ok, String title, String version, boolean compatible,
                    List<String> presets, String error) {
            this(url, ok, title, version, compatible, presets, error, null, null);
        }

        public Info withProvider(String id) {
            return new Info(url, ok, title, version, compatible, presets, error, language, id, presetLabels, presetLanguages);
        }
    }

    /** 探测是否可用及可选预设；不可用时通过 Info 返回原因。 */
    Info probe(String endpoint);

    // Preserve the provider SPI for plugins compiled against the original judge video server.
    @Override byte[] synthesize(Request request) throws IOException, InterruptedException;

    /** 后端在给定地址上是否支持原生批量合成（如支持 GPU 批处理的 Qwen3-TTS Base WebUI）。 */
    default boolean supportsBatch(String endpoint) {
        return false;
    }

    /**
     * 批量合成同一后端的多段配音（按输入顺序返回对应 WAV）。
     * 默认逐条回退到 {@link #synthesize(Request)}，支持 GPU 批处理的后端可覆写为单次批量推理。
     */
    default List<byte[]> synthesizeBatch(List<Request> requests) throws IOException, InterruptedException {
        List<byte[]> out = new java.util.ArrayList<>(requests.size());
        for (Request request : requests) out.add(synthesize(request));
        return out;
    }

    @FunctionalInterface interface AudioStore extends SpeechSynthesizer.AudioStore {}

    default void synthesizeAndStore(Request request, AudioStore target) throws IOException, InterruptedException {
        SpeechSynthesizer.super.synthesizeAndStore(request,target);
    }

    @Override default void synthesizeAndStore(Request request, SpeechSynthesizer.AudioStore target)
            throws IOException, InterruptedException {
        synthesizeAndStore(request,(AudioStore)target::save);
    }

    /**
     * 缓存中的音色标识，与文本、时长系数共同生成键。
     * 默认按后端隔离；影响声音的额外设置应加入标识。IndexTTS 覆盖此方法以兼容历史缓存。
     */
    default String cacheIdentity(Request request) {
        return id() + "\u0001" + request.preset() + languageSuffix(request);
    }

    /** 缓存标识里的语言：中文不加（沿用以前的缓存），其他语言加上语言名。 */
    static String languageSuffix(Request request) {
        return request.language() == null || "zh-CN".equals(request.language()) ? ""
                : "\u0001" + request.language();
    }
}
