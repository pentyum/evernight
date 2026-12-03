package moe.pentyum.evernight.agent.media.tts;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

import java.io.IOException;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * index-tts WebUI（Gradio 5）客户端。走网页本身使用的队列协议（queue/join + queue/data SSE），
 * 同一个 session 里先刷新预设列表、再加载预设，最后用预设的参考音频与参数调用 gen_single 合成语音。
 *
 * <p>输入参数按组件 id 对齐：gen_single 的每个输入若能由预设加载结果提供就用预设的值，否则用页面默认值；
 * 文本框填台词，"时长系数"滑块填语速。这样 WebUI 增减参数时不必改代码。
 *
 * <p>语言：gen_single 里标签含「语言 / language」的下拉框或单选框是语言选项。英文台词选其中的英文项
 * （English / 英文 / en……），中文台词沿用预设；WebUI 没有语言选项时由它按台词自动识别。
 */
final class IndexTtsClient {

    private static final String REFRESH = "refresh_preset_choices";
    private static final String LOAD = "on_preset_load";
    private static final String GEN = "gen_single";
    /** 推流连续多久没有任何消息（Gradio 生成期间会推进度/心跳）就判定连接挂死。 */
    static final long IDLE_MS = GradioClient.IDLE_MS;
    /** 单次调用的总时长上限（2000 字整段合成正常约 4 分钟）。 */
    static final long MAX_CALL_MS = GradioClient.MAX_CALL_MS;

    private final GradioClient transport;
    private final String base;
    private final JsonMapper json;

    // 会话（懒加载）
    private String session;
    private final Map<String, Map<Integer, JsonNode>> presetValues = new HashMap<>();
    /** 推流空闲超时（测试可调短）。 */
    long idleMs = IDLE_MS;

    IndexTtsClient(String baseUrl, HttpClient http, JsonMapper json) {
        String b = baseUrl == null ? "" : baseUrl.strip();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        if (!b.isEmpty() && !b.matches("(?i)^https?://.*")) {
            b = "http://" + b;
        }
        this.transport = new GradioClient(b, http, json);
        this.base = b;
        this.json = json;
    }

    String base() {
        return base;
    }

    /** 探测：WebUI 是否可达、接口是否兼容、有哪些预设。不抛异常。 */
    TtsProvider.Info probe() {
        try {
            JsonNode cfg = config();
            String title = title(cfg);
            String version = cfg.path("version").asString("");
            Set<String> names = new HashSet<>();
            cfg.path("dependencies").forEach(d -> names.add(d.path("api_name").asString("")));
            boolean compatible = names.containsAll(List.of(REFRESH, LOAD, GEN));
            if (!compatible) {
                return new TtsProvider.Info(base, true, title, version, false, List.of(),
                        "这个 Gradio 应用没有 " + REFRESH + " / " + LOAD + " / " + GEN + " 接口，不是带预设的 index-tts WebUI");
            }
            return new TtsProvider.Info(base, true, title, version, true, presets(), null, languageControl(cfg));
        } catch (Exception e) {
            return new TtsProvider.Info(base, false, "", "", false, List.of(), TtsException.message(e));
        }
    }

    private static final Pattern H2 = Pattern.compile("<h\\d[^>]*>\\s*([^<]+?)\\s*</h\\d>");
    private static final Pattern LANGUAGE_LABEL = Pattern.compile("(?i)语言|语种|language|\\blang\\b");
    private static final Pattern ENGLISH_CHOICE = Pattern.compile("(?i)^(en|en[-_ ]?us|en[-_ ]?gb|english|英文|英语)$|english|英文|英语");
    private static final Pattern CHINESE_CHOICE = Pattern.compile("(?i)^(zh|zh[-_ ]?cn|chinese|中文|汉语|普通话)$|chinese|中文|普通话");

    /** gen_single 的输入里是不是语言选项（标签含「语言 / language」的下拉框或单选框）。 */
    private static boolean isLanguageControl(JsonNode comp) {
        String type = comp.path("type").asString("");
        return ("dropdown".equals(type) || "radio".equals(type))
                && LANGUAGE_LABEL.matcher(comp.path("props").path("label").asString("")).find();
    }

    /** 语言选项的可选值：[[显示名, 值], …] 或 [值, …]，返回 显示名 → 值。 */
    private static Map<String, JsonNode> choices(JsonNode comp) {
        Map<String, JsonNode> out = new java.util.LinkedHashMap<>();
        for (JsonNode c : comp.path("props").path("choices")) {
            if (c.isArray()) {
                out.put(c.path(0).asString(c.path(1).asString("")), c.path(1));
            } else {
                out.put(c.asString(""), c);
            }
        }
        return out;
    }

    /** 某种语言对应的选项值；找不到返回 null（沿用预设或页面默认值）。 */
    static JsonNode languageChoice(JsonNode comp, String language) {
        Pattern want = "en".equals(language) ? ENGLISH_CHOICE : CHINESE_CHOICE;
        for (Map.Entry<String, JsonNode> e : choices(comp).entrySet()) {
            if (want.matcher(e.getKey()).find() || want.matcher(e.getValue().asString("")).find()) {
                return e.getValue();
            }
        }
        return null;
    }

    /** 探测结果里的语言选项说明（「语言：中文 / English」）；没有语言选项返回 null。 */
    private static String languageControl(JsonNode cfg) {
        try {
            for (int id : ids(dependency(cfg, GEN), "inputs")) {
                JsonNode comp = component(cfg, id);
                if (isLanguageControl(comp)) {
                    return comp.path("props").path("label").asString("") + "：" + String.join(" / ", choices(comp).keySet());
                }
            }
        } catch (IOException e) {
            return null;
        }
        return null;
    }

    private static String title(JsonNode cfg) {
        for (JsonNode c : cfg.path("components")) {
            if ("html".equals(c.path("type").asString(""))) {
                Matcher m = H2.matcher(c.path("props").path("value").asString(""));
                if (m.find()) {
                    return m.group(1);
                }
            }
        }
        return cfg.path("title").asString("Gradio");
    }

    /** 当前 WebUI 中的预设名（不含空白项）。 */
    List<String> presets() throws IOException, InterruptedException {
        JsonNode out = run(REFRESH, json.createArrayNode());
        List<String> names = new ArrayList<>();
        if (out.size() > 0) {
            for (JsonNode c : out.get(0).path("choices")) {
                String v = c.isArray() ? c.path(1).asString("") : c.asString("");
                if (!v.isBlank()) {
                    names.add(v);
                }
            }
        }
        return names;
    }

    /** 用预设合成一句话，返回 WAV 字节。 */
    byte[] synthesize(String preset, String text, double durationFactor) throws IOException, InterruptedException {
        return synthesize(preset, text, durationFactor, Map.of());
    }

    byte[] synthesize(String preset, String text, double durationFactor, Map<String, Object> overrides)
            throws IOException, InterruptedException {
        return synthesize(preset, text, durationFactor, overrides, "zh-CN");
    }

    /**
     * 用预设合成，并按组件标签覆盖部分参数（如 {"情感控制方式": "使用情感向量控制", "平静": 1.0}）；
     * 未覆盖的参数沿用预设，预设里没有的用页面默认值。WebUI 有语言选项时按 language 选（见类说明）。
     */
    byte[] synthesize(String preset, String text, double durationFactor, Map<String, Object> overrides,
                      String language) throws IOException, InterruptedException {
        JsonNode cfg = config();
        Map<Integer, JsonNode> values = presetValues.get(preset);
        if (values == null) {
            if (session == null) {
                session = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
                presets();   // 预设下拉框的可选项是按会话更新的：先刷新，加载预设时才能通过校验
            }
            ArrayNode args = json.createArrayNode().add(preset);
            JsonNode out = run(LOAD, args);
            int[] ids = ids(dependency(cfg, LOAD), "outputs");
            values = new HashMap<>();
            for (int i = 0; i < ids.length && i < out.size(); i++) {
                values.put(ids[i], unwrap(out.get(i)));
            }
            presetValues.put(preset, values);
        }
        return generate(cfg, values, text, durationFactor, overrides, language);
    }

    /** 本地参考音频先上传到远端，不依赖远程预设或远端文件路径。 */
    byte[] synthesizeReference(byte[] audio, String fileName, String text, double factor,
                               Map<String, Object> overrides, String language) throws IOException, InterruptedException {
        JsonNode cfg = config();
        Map<Integer, JsonNode> values = new HashMap<>();
        for (int id : ids(dependency(cfg, GEN), "inputs")) {
            if ("audio".equals(component(cfg, id).path("type").asString())) {
                values.put(id, transport.upload(audio, fileName));
                break; // gen_single 的第一个音频输入是音色参考，后面的情感参考保持默认。
            }
        }
        if (values.isEmpty()) throw new IOException("IndexTTS gen_single 缺少参考音频输入");
        return generate(cfg, values, text, factor, overrides, language);
    }

    private byte[] generate(JsonNode cfg, Map<Integer, JsonNode> values, String text, double durationFactor,
                            Map<String, Object> overrides, String language) throws IOException, InterruptedException {
        JsonNode dep = dependency(cfg, GEN);
        int[] inputs = ids(dep, "inputs");
        ArrayNode args = json.createArrayNode();
        boolean textSet = false;
        for (int id : inputs) {
            JsonNode comp = component(cfg, id);
            String type = comp.path("type").asString("");
            String label = comp.path("props").path("label").asString("");
            // 中文台词沿用预设里的语言（与以前一致）；其他语言选对应的项
            JsonNode lang = language != null && !"zh-CN".equals(language) && isLanguageControl(comp)
                    ? languageChoice(comp, language) : null;
            if (!label.isEmpty() && overrides.containsKey(label)) {
                args.add(json.valueToTree(overrides.get(label)));
            } else if (lang != null) {
                args.add(lang);
            } else if (values.containsKey(id)) {
                args.add(values.get(id));
            } else if (!textSet && "textbox".equals(type)) {
                args.add(text);
                textSet = true;
            } else if ("slider".equals(type) && label.contains("时长")) {
                args.add(durationFactor);
            } else {
                args.add(comp.path("props").path("value"));
            }
        }
        if (!textSet) {
            throw new IOException("gen_single 没有文本输入框，WebUI 版本不兼容");
        }
        JsonNode out = run(GEN, args);
        JsonNode file = unwrap(out.path(0));
        String path = file.path("path").asString("");
        if (path.isEmpty()) {
            throw new IOException("TTS 没有返回音频");
        }
        return download(path);
    }

    private byte[] download(String path) throws IOException, InterruptedException {
        return transport.download(path);
    }

    // ------------------------------------------------------------------ Gradio 协议

    private JsonNode config() throws IOException, InterruptedException {
        return transport.config();
    }

    private static JsonNode dependency(JsonNode cfg, String apiName) throws IOException {
        for (JsonNode d : cfg.path("dependencies")) {
            if (apiName.equals(d.path("api_name").asString(""))) {
                return d;
            }
        }
        throw new IOException("WebUI 缺少接口 " + apiName);
    }

    private static int[] ids(JsonNode dep, String field) {
        JsonNode a = dep.path(field);
        int[] out = new int[a.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = a.get(i).asInt(-1);
        }
        return out;
    }

    private static JsonNode component(JsonNode cfg, int id) {
        for (JsonNode c : cfg.path("components")) {
            if (c.path("id").asInt(-1) == id) {
                return c;
            }
        }
        return missing();
    }

    private static JsonNode missing() {
        return tools.jackson.databind.node.MissingNode.getInstance();
    }

    /** 事件输出里的 {"__type__":"update","value":…} 取出 value。 */
    private static JsonNode unwrap(JsonNode n) {
        if (n != null && n.isObject() && "update".equals(n.path("__type__").asString("")) ) {
            return n.has("value") ? n.get("value") : n;
        }
        return n == null ? missing() : n;
    }

    /** 排队执行一个事件并等待结果，返回 output.data。 */
    private JsonNode run(String apiName, ArrayNode data) throws IOException, InterruptedException {
        transport.idleMs = idleMs;
        return transport.run(apiName, data);
    }
}
