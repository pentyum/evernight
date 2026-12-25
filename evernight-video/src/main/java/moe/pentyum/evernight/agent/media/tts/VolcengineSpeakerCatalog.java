package moe.pentyum.evernight.agent.media.tts;

import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/** 火山官方公开的 TTS 3.0 目录、服务器自行配置的音色，以及自定义上游 API 自动拉取的音色目录。 */
public final class VolcengineSpeakerCatalog {
    private static final URI SOURCE = URI.create("https://docs.volcengine.com/docs/zh/doubao-voice/voice-list-3-0-1.md");
    private final boolean official;
    private final String prefix;
    private final Path cache;
    private final Path hiddenFile;
    private final List<String> preferred;
    private final VolcengineVoices config;
    private volatile String remoteBaseUrl;
    private final VolcengineCredentials credentials;
    private final JsonMapper json;
    private final Consumer<String> onModelDetected;
    private volatile Map<String, Boolean> visibilityOverrides;
    private record Inventory(Map<String, VolcengineVoices.Voice> presets, Set<String> defaultVisible) {
        boolean visible(String id, Map<String, Boolean> overrides) {
            return overrides.getOrDefault(id, defaultVisible.contains(id));
        }
    }
    private volatile Inventory inventory;

    public VolcengineSpeakerCatalog(TtsConfig props, VolcengineVoices config) throws IOException {
        this.official = true;
        this.prefix = VolcengineTtsProvider.PREFIX;
        this.cache = Path.of(props.cacheDir(), "volcengine-3-speakers.tsv");
        this.config = config;
        this.hiddenFile = Path.of(props.outputDir(), ".settings", "volcengine-hidden.txt");
        this.remoteBaseUrl = null;
        this.credentials = null;
        this.json = null;
        this.onModelDetected = null;
        this.visibilityOverrides = readOverrides(hiddenFile);
        try (var in = java.util.Objects.requireNonNull(VolcengineSpeakerCatalog.class.getResourceAsStream("/evernight-video/volcengine-default-speakers.txt"))) {
            preferred = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
        Map<String, VolcengineVoices.Voice> published;
        try (var in = java.util.Objects.requireNonNull(VolcengineSpeakerCatalog.class.getResourceAsStream("/evernight-video/volcengine-speakers.tsv"))) {
            published = readSnapshot(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        if (Files.isRegularFile(cache)) {
            try { published = readSnapshot(Files.readString(cache)); }
            catch (IOException e) { LoggerFactory.getLogger(getClass()).warn("音色目录缓存读取失败，使用随包目录", e); }
        }
        inventory = merge(published);
    }

    VolcengineSpeakerCatalog(TtsConfig props, String endpointId, String baseUrl, VolcengineCredentials credentials,
                             JsonMapper json, Consumer<String> onModelDetected) throws IOException {
        this.official = false;
        this.prefix = VolcengineEndpoints.presetPrefix(endpointId);
        this.cache = Path.of(props.cacheDir(), "volcengine-" + endpointId + "-speakers.json");
        this.config = new VolcengineVoices(List.of(), false);
        this.hiddenFile = Path.of(props.outputDir(), ".settings", "volcengine-" + endpointId + "-hidden.txt");
        this.preferred = List.of();
        this.remoteBaseUrl = baseUrl;
        this.credentials = credentials;
        this.json = json;
        this.onModelDetected = onModelDetected;
        this.visibilityOverrides = readOverrides(hiddenFile);
        Map<String, VolcengineVoices.Voice> cached = Map.of();
        if (Files.isRegularFile(cache)) {
            try { cached = readRemoteCache(Files.readString(cache)); }
            catch (IOException e) { LoggerFactory.getLogger(getClass()).warn("自定义火山上游音色缓存读取失败：{}", baseUrl, e); }
        }
        inventory = remoteInventory(cached);
    }

    private static Map<String, Boolean> readOverrides(Path file) throws IOException {
        var overrides = new TreeMap<String, Boolean>();
        if (Files.exists(file)) {
            for (String line : Files.readAllLines(file)) {
                // Earlier files contain only unprefixed IDs explicitly hidden by the user.
                if (line.startsWith("+\t")) overrides.put(line.substring(2), true);
                else if (!line.isBlank()) overrides.put(line, false);
            }
        }
        return Map.copyOf(overrides);
    }

    Map<String, VolcengineVoices.Voice> presets() { return inventory.presets(); }
    String prefix() { return prefix; }
    void setRemoteBaseUrl(String baseUrl) {
        if (!official) this.remoteBaseUrl = baseUrl;
    }

    public record Entry(String id, String name, String language, boolean hidden) {}
    public record View(boolean publicVoices, List<Entry> voices, String source) {
        public View(boolean publicVoices, List<Entry> voices) {
            this(publicVoices, voices, publicVoices ? "official" : "config");
        }
    }

    Map<String, VolcengineVoices.Voice> visiblePresets() {
        var current = inventory;
        var overrides = visibilityOverrides;
        var result = new LinkedHashMap<String, VolcengineVoices.Voice>();
        current.presets().forEach((preset, voice) -> {
            if (current.visible(voice.id(), overrides)) result.put(preset, voice);
        });
        return result;
    }

    public View view() {
        var current = inventory;
        var overrides = visibilityOverrides;
        String source = !official ? "remote" : config.includePublicVoices() ? "official" : "config";
        return new View(!official || config.includePublicVoices(), current.presets().values().stream().map(v ->
                new Entry(v.id(), v.name(), v.primaryLanguage(), !current.visible(v.id(), overrides))).toList(), source);
    }

    public synchronized View setHidden(List<String> ids, boolean hide) {
        if (ids == null || ids.isEmpty()) throw new TtsException(400, "请选择要更新的音色");
        var updated = new TreeMap<>(visibilityOverrides);
        for (String id : ids) {
            if (!inventory.presets().containsKey(prefix + id)) throw new TtsException(400, "音色目录已变更，请刷新");
            updated.put(id, !hide);
        }
        var lines = new StringBuilder();
        updated.forEach((id, shown) -> lines.append(shown ? "+\t" : "").append(id).append('\n'));
        try { writeAtomically(hiddenFile, lines); }
        catch (IOException e) { throw new TtsException(500, "未能保存音色显示设置"); }
        visibilityOverrides = Map.copyOf(updated);
        return view();
    }

    private static void writeAtomically(Path file, CharSequence data) throws IOException {
        var temp = Files.createTempFile(Files.createDirectories(file.getParent()), ".voices-", ".tmp");
        try {
            Files.writeString(temp, data);
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }

    private Inventory remoteInventory(Map<String, VolcengineVoices.Voice> voices) {
        var result = new LinkedHashMap<String, VolcengineVoices.Voice>();
        var defaults = new LinkedHashSet<String>();
        voices.forEach((id, voice) -> {
            result.put(prefix + id, voice);
            defaults.add(id);
        });
        return new Inventory(Collections.unmodifiableMap(result), Set.copyOf(defaults));
    }

    private Inventory merge(Map<String, VolcengineVoices.Voice> published) {
        var result = new LinkedHashMap<>(config.byPreset(prefix));
        // 预置音色以 3.0 官方表为准，复刻音色使用账号自己的 ID。
        result.entrySet().removeIf(entry -> !entry.getValue().cloned() && !published.containsKey(entry.getValue().id()));
        result.replaceAll((key, voice) -> {
            var official = published.get(voice.id());
            if (voice.language() != null || voice.cloned() || official == null) return voice;
            return new VolcengineVoices.Voice(voice.id(),voice.name(),false,voice.model(),official.language());
        });
        var defaults = new LinkedHashSet<String>();
        result.values().forEach(v -> defaults.add(v.id()));
        if (!config.includePublicVoices()) return new Inventory(Collections.unmodifiableMap(result), Set.copyOf(defaults));
        published.forEach((id, voice) -> result.putIfAbsent(prefix + id, voice));
        // Explicitly configured voices are opt-ins. Fill remaining public slots from the shortlist.
        var candidates = new LinkedHashSet<>(preferred);
        candidates.addAll(published.keySet());
        var counts = new HashMap<String, Integer>();
        for (String id : candidates) {
            if (!published.containsKey(id)) continue;
            String lang = result.get(prefix + id).languageCode();
            if ((lang.equals("zh-CN") || lang.equals("en")) && counts.getOrDefault(lang, 0) < 20) {
                counts.merge(lang, 1, Integer::sum);
                defaults.add(id);
            }
        }
        return new Inventory(Collections.unmodifiableMap(result), Set.copyOf(defaults));
    }

    record RemoteSnapshot(Map<String, VolcengineVoices.Voice> voices, String detectedModel) {}

    RemoteSnapshot fetchRemote(String apiKey) {
        if (official) throw new IllegalStateException("官方目录请调用 refresh()");
        URI voicesUri = URI.create(remoteBaseUrl + "/api/v3/tts/voices");
        var builder = HttpRequest.newBuilder(voicesUri).timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json").GET();
        if (apiKey != null && !apiKey.isBlank()) builder.header("X-Api-Key", apiKey);
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build()) {
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status == 401 || status == 403) {
                throw new TtsException(502, "上游拒绝访问音色列表（HTTP " + status + "），请检查 API Key");
            }
            if (status != 200) {
                throw new TtsException(502, "获取上游音色列表失败（HTTP " + status + "）");
            }
            JsonNode root = json.readTree(response.body());
            var voices = parseRemoteVoices(root);
            String detectedModel = probeRemoteModel(client, remoteBaseUrl, json);
            return new RemoteSnapshot(voices, detectedModel);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TtsException(503, "上游音色列表同步已中断");
        } catch (TtsException e) {
            throw e;
        } catch (java.net.ConnectException e) {
            throw new TtsException(502, "无法连接到上游地址 " + remoteBaseUrl + "，请检查网络、端口或本地 DNS 解析");
        } catch (java.net.UnknownHostException e) {
            throw new TtsException(502, "无法解析上游主机名：" + e.getMessage());
        } catch (java.net.http.HttpTimeoutException e) {
            throw new TtsException(504, "请求上游音色列表超时：" + remoteBaseUrl);
        } catch (Exception e) {
            String detail = e.getMessage();
            if (detail == null || detail.isBlank()) detail = e.getClass().getSimpleName();
            throw new TtsException(502, "无法获取上游音色列表：" + detail);
        }
    }

    synchronized View applyRemote(RemoteSnapshot snapshot) {
        var rows = new ArrayList<Map<String, String>>();
        snapshot.voices().values().forEach(v -> rows.add(Map.of(
                "id", v.id(), "name", v.name(), "language", v.languageCode())));
        try {
            writeAtomically(cache, json.writeValueAsString(rows));
        } catch (IOException e) {
            throw new TtsException(500, "上游音色已拉取，但写入本地缓存失败：" + e.getMessage());
        }
        inventory = remoteInventory(snapshot.voices());
        if (snapshot.detectedModel() != null && onModelDetected != null) {
            onModelDetected.accept(snapshot.detectedModel());
        }
        return view();
    }

    static String probeRemoteModel(HttpClient client, String baseUrl, JsonMapper json) {
        for (String path : List.of("/tts/health", "/health")) {
            try {
                var req = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(4))
                        .header("Accept", "application/json").GET().build();
                var resp = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() != 200) continue;
                JsonNode root = json.readTree(resp.body());
                String model = root.path("model").asString("").strip();
                if (!model.isEmpty() && model.length() <= 128) return model;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (IOException e) {
                return null;
            } catch (Exception ignored) { /* Optional health metadata */ }
        }
        return null;
    }

    public synchronized View refresh() {
        if (!official) {
            if (credentials == null || !credentials.configured()) {
                throw new TtsException(400, "请先为该上游配置或保存 API Key，再同步上游音色");
            }
            return applyRemote(fetchRemote(credentials.active()));
        }
        if (!config.includePublicVoices()) throw new TtsException(400, "当前使用自定义音色列表。启用公开音色后可同步公开目录。");
        var request = HttpRequest.newBuilder(SOURCE).timeout(Duration.ofSeconds(20)).header("Accept", "text/markdown").GET().build();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
            var published = parsePublished(response.body());
            var merged = merge(published);
            var data = new StringBuilder();
            published.forEach((id, voice) -> data.append(id).append('\t').append(voice.name()).append('\t').append(voice.languageCode()).append('\n'));
            writeAtomically(cache, data);
            inventory = merged;
            return view();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TtsException(503, "音色目录同步已中断");
        } catch (IOException e) {
            throw new TtsException(502, "音色目录同步失败，已保留原目录：" + e.getMessage());
        }
    }

    void deleteFiles() throws IOException {
        Files.deleteIfExists(cache);
        Files.deleteIfExists(hiddenFile);
    }

    private Map<String, VolcengineVoices.Voice> readRemoteCache(String raw) throws IOException {
        var entries = new LinkedHashMap<String, VolcengineVoices.Voice>();
        JsonNode root = json.readTree(raw);
        if (!root.isArray()) throw new IOException("无效的自定义音色缓存");
        for (JsonNode item : root) {
            String id = item.path("id").asString("").strip();
            String name = item.path("name").asString("").strip();
            String lang = item.path("language").asString("").strip();
            if (id.isEmpty() || !VolcengineVoices.safeCustomId(id)) continue;
            entries.put(id, new VolcengineVoices.Voice(id, name.isEmpty() ? id : name, true, null, lang.isEmpty() ? null : lang));
        }
        return entries;
    }

    static Map<String, VolcengineVoices.Voice> parseRemoteVoices(JsonNode root) throws IOException {
        JsonNode array = root.isArray() ? root
                : root.path("voices").isArray() ? root.path("voices")
                : root.path("data").isArray() ? root.path("data")
                : root.path("data").path("voices").isArray() ? root.path("data").path("voices") : null;
        if (array == null) throw new IOException("上游音色接口返回的 JSON 缺少 voices 数组");
        var entries = new LinkedHashMap<String, VolcengineVoices.Voice>();
        for (JsonNode item : array) {
            String id = firstText(item, "speaker_id", "id", "voice_id", "voice_type", "name");
            if (id.isEmpty() || !VolcengineVoices.safeCustomId(id)) continue;
            String name = firstText(item, "name", "display_name", "title", "speaker_id", "id");
            String language = parseRemoteLanguage(item);
            entries.putIfAbsent(id, new VolcengineVoices.Voice(id, name.isEmpty() ? id : name, true, null, language));
        }
        return entries;
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = node.path(field).asString("").strip();
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static String parseRemoteLanguage(JsonNode item) {
        JsonNode langNode = item.get("language");
        if (langNode == null || langNode.isNull()) langNode = item.get("language_code");
        boolean clonedLike = item.has("x_vector_only") || item.has("speaker_status")
                || item.path("preset").asString("").startsWith("qwen3:") || item.path("cloned").asBoolean(false);
        if (langNode == null || langNode.isNull()) return "*";
        if (langNode.isNumber()) {
            if (clonedLike) return "*";
            int code = langNode.asInt(-1);
            return code == 0 ? "zh-CN" : (code == 1 || code == 62) ? "en" : null;
        }
        String raw = langNode.asString("").strip();
        if (raw.isEmpty()) return "*";
        String low = raw.toLowerCase(Locale.ROOT);
        if (low.equals("*") || low.equals("auto") || low.equals("multi") || low.equals("multilingual") || low.equals("通用") || low.equals("多语种")) {
            return "*";
        }
        if (clonedLike) return "*";
        try { return TtsProvider.language(raw); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private static Map<String, VolcengineVoices.Voice> readSnapshot(String tsv) throws IOException {
        var entries = new LinkedHashMap<String, VolcengineVoices.Voice>();
        for (String line : tsv.lines().toList()) {
            String[] parts = line.split("\t", -1);
            if (parts.length != 3 || parts[1].isBlank() || !VolcengineVoices.publicId(parts[0]) || !Set.of("zh-CN","en","").contains(parts[2])) throw new IOException("无效的音色目录缓存");
            entries.put(parts[0], new VolcengineVoices.Voice(parts[0],parts[1],false,null,parts[2]));
        }
        if (entries.isEmpty()) throw new IOException("音色目录为空");
        return entries;
    }

    static Map<String, VolcengineVoices.Voice> parsePublished(String markdown) throws IOException {
        var entries = new LinkedHashMap<String, VolcengineVoices.Voice>();
        boolean catalog = false, table = false;
        for (String line : markdown.lines().toList()) {
            line = line.replace("\uFEFF", "").strip();
            if (line.startsWith("# ")) catalog = line.contains("豆包语音合成模型3.0");
            if (!line.startsWith("|")) { table = false; continue; }
            if (!catalog) continue;
            var cells = line.replace("\\-", "-").replace("<br>", "").replace("**", "").split("\\|", -1);
            if (cells.length < 6) continue;
            String name = cells[2].strip(), id = cells[3].strip();
            if (id.replace("*", "").equals("voice_type")) {
                table = name.contains("音色名称");
            } else if (table && !id.startsWith("---")) {
                if (!VolcengineVoices.publicId(id) || name.isBlank() || name.contains("\t")) throw new IOException("官方音色表结构已变化");
                String nativeLanguage = cells[4].strip();
                String language = nativeLanguage.startsWith("英语") ? "en"
                        : nativeLanguage.startsWith("中文") || nativeLanguage.startsWith("粤语") || nativeLanguage.endsWith("话") ? "zh-CN" : null;
                entries.putIfAbsent(id,new VolcengineVoices.Voice(id,name,false,null,language));
            }
        }
        if (entries.isEmpty()) throw new IOException("未找到官方 TTS 3.0 音色表");
        return entries;
    }
}
