package moe.pentyum.evernight.agent.media.tts;

import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 火山引擎豆包语音 3.0 API 上游地址列表。
 * 官方默认地址固定排在首位且不可删除；自定义地址独立保存密钥、音色缓存和隐藏状态，可同时在生成页使用。
 */
public final class VolcengineEndpoints {
    public static final String OFFICIAL_ID = "default";
    public static final String OFFICIAL_BASE_URL = "https://" + VolcengineTtsProvider.HOST;
    static final String OFFICIAL_LABEL = "官方默认";

    private final TtsConfig props;
    private final JsonMapper json;
    private final Path configFile;
    private final Endpoint official;
    private final Map<String, Endpoint> custom = new LinkedHashMap<>();

    public record EndpointView(String id, String baseUrl, String name, boolean official, String keySource,
                               String modelId, int voiceCount, int visibleVoiceCount) {}

    public record ProbeGroup(String id, String name, String baseUrl, boolean official, boolean ok,
                             String error, String modelId, int presetCount) {}

    public record PresetRef(Endpoint endpoint, String speakerId) {}

    private record SavedEntry(String id, String baseUrl, String name, String modelId) {}

    public static final class Endpoint {
        private final String id;
        private volatile String baseUrl;
        private volatile String name;
        private final boolean official;
        private volatile String modelId;
        private final URI streamingOverride;
        private final VolcengineCredentials credentials;
        private final VolcengineSpeakerCatalog catalog;

        Endpoint(String id, String baseUrl, String name, boolean official, String modelId, URI streamingOverride,
                 VolcengineCredentials credentials, VolcengineSpeakerCatalog catalog) {
            this.id = id;
            this.baseUrl = baseUrl;
            this.name = name;
            this.official = official;
            this.modelId = modelId == null || modelId.isBlank() ? null : modelId.strip();
            this.streamingOverride = streamingOverride;
            this.credentials = credentials;
            this.catalog = catalog;
        }

        public String id() { return id; }
        public String baseUrl() { return baseUrl; }
        public String name() { return name; }
        public boolean official() { return official; }
        public String modelId() { return modelId; }
        public VolcengineCredentials credentials() { return credentials; }
        public VolcengineSpeakerCatalog catalog() { return catalog; }

        public String prefix() { return presetPrefix(id); }

        public String displayName() {
            if (official) return OFFICIAL_LABEL;
            return name != null && !name.isBlank() ? name : defaultLabel(baseUrl);
        }

        public String effectiveModelId() {
            return official ? VolcengineTtsProvider.MODEL : modelId;
        }

        public URI streamingBaseUri() {
            return streamingOverride != null ? streamingOverride : URI.create(baseUrl + "/api/v3/text-to-speech/");
        }

        public URI wsStreamingBaseUri() {
            if (streamingOverride != null) {
                String raw = streamingOverride.toString();
                if (raw.startsWith("https://")) return URI.create("wss://" + raw.substring(8));
                if (raw.startsWith("http://")) return URI.create("ws://" + raw.substring(7));
                return streamingOverride;
            }
            String wsBase = baseUrl.startsWith("https://") ? "wss://" + baseUrl.substring(8)
                    : "ws://" + baseUrl.substring(7);
            return URI.create(wsBase + "/api/v3/text-to-speech/");
        }

        public EndpointView view() {
            return new EndpointView(id, baseUrl, displayName(), official, credentials.source(),
                    effectiveModelId(), catalog.presets().size(), catalog.visiblePresets().size());
        }

        public ProbeGroup probeGroup() {
            boolean hasKey = credentials.configured();
            var visible = catalog.visiblePresets();
            String error = !hasKey ? "请先配置 API Key"
                    : visible.isEmpty() ? (official ? "请在视频服务器配置火山引擎音色" : "请先同步上游音色列表") : null;
            return new ProbeGroup(id, displayName(), baseUrl, official, error == null, error,
                    effectiveModelId(), error == null ? visible.size() : 0);
        }
    }

    public VolcengineEndpoints(TtsConfig props, JsonMapper json, VolcengineCredentials officialCredentials,
                               VolcengineSpeakerCatalog officialCatalog) throws IOException {
        this.props = props;
        this.json = json;
        this.configFile = Path.of(props.outputDir(), ".settings", "volcengine-endpoints.json");
        this.official = new Endpoint(OFFICIAL_ID, OFFICIAL_BASE_URL, OFFICIAL_LABEL, true,
                VolcengineTtsProvider.MODEL, null, officialCredentials, officialCatalog);
        loadSaved();
    }

    /** Single-endpoint wrapper preserving legacy unit-test constructors. */
    static VolcengineEndpoints single(URI streamingEndpoint, VolcengineCredentials credentials,
                                      VolcengineSpeakerCatalog catalog) {
        return new VolcengineEndpoints(streamingEndpoint, credentials, catalog);
    }

    private VolcengineEndpoints(URI streamingEndpoint, VolcengineCredentials credentials,
                                VolcengineSpeakerCatalog catalog) {
        this.props = null;
        this.json = null;
        this.configFile = null;
        String baseUrl = streamingEndpoint != null ? extractBaseUrl(streamingEndpoint) : OFFICIAL_BASE_URL;
        this.official = new Endpoint(OFFICIAL_ID, baseUrl, OFFICIAL_LABEL, true,
                VolcengineTtsProvider.MODEL, streamingEndpoint, credentials, catalog);
    }

    private static String extractBaseUrl(URI uri) {
        String raw = uri.toString().replaceAll("/+$", "");
        int v3 = raw.indexOf("/api/v3");
        return v3 > 0 ? raw.substring(0, v3) : raw;
    }

    public static String presetPrefix(String endpointId) {
        return endpointId == null || endpointId.isBlank() || OFFICIAL_ID.equals(endpointId)
                ? VolcengineTtsProvider.PREFIX
                : TtsPresets.VOLCENGINE_SCOPED + endpointId + ":";
    }

    public static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) throw new TtsException(400, "请输入上游 API Base URL");
        String trimmed = raw.strip();
        // Accept pasted documentation templates like .../api/v3/text-to-speech/{voice_id}/streaming
        int apiIdx = trimmed.indexOf("/api/v3");
        if (apiIdx > 0) trimmed = trimmed.substring(0, apiIdx);
        URI uri;
        try {
            uri = URI.create(trimmed).normalize();
        } catch (IllegalArgumentException e) {
            throw new TtsException(400, "Base URL 格式无效，请输入完整的 http:// 或 https:// 地址");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new TtsException(400, "Base URL 须以 http:// 或 https:// 开头");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) throw new TtsException(400, "Base URL 缺少有效主机名");
        if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new TtsException(400, "Base URL 不能包含认证信息、查询参数或锚点");
        }
        int port = uri.getPort();
        if (port == 0 || port > 65535) throw new TtsException(400, "Base URL 端口号无效");
        boolean defaultPort = ("https".equals(scheme) && port == 443) || ("http".equals(scheme) && port == 80);
        String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceAll("/+$", "");
        String authority = host.toLowerCase(Locale.ROOT) + (port > 0 && !defaultPort ? ":" + port : "");
        return scheme + "://" + authority + path;
    }

    static String defaultLabel(String baseUrl) {
        URI uri = URI.create(baseUrl);
        String host = uri.getHost();
        String port = uri.getPort() > 0 ? ":" + uri.getPort() : "";
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        return host + port + path;
    }

    private static String cleanName(String name) {
        if (name == null) return "";
        String cleaned = name.strip().replaceAll("[\\r\\n\\t]+", " ");
        if (cleaned.length() > 48) throw new TtsException(400, "上游名称不能超过 48 个字符");
        return cleaned;
    }

    private String newId(String baseUrl) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(baseUrl.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : hash) hex.append(String.format("%02x", b));
            for (int len = 8; len <= hex.length(); len += 2) {
                String candidate = hex.substring(0, len);
                if (!OFFICIAL_ID.equals(candidate) && !custom.containsKey(candidate)) return candidate;
            }
            throw new IllegalStateException("Unable to allocate endpoint ID");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void loadSaved() throws IOException {
        if (configFile == null || !Files.isRegularFile(configFile)) return;
        try {
            JsonNode root = json.readTree(Files.readString(configFile));
            if (!root.isArray()) return;
            for (JsonNode item : root) {
                String id = item.path("id").asString("").strip();
                String rawUrl = item.path("baseUrl").asString("").strip();
                if (id.isEmpty() || OFFICIAL_ID.equals(id) || !id.matches("[a-z0-9-]+") || rawUrl.isEmpty()) continue;
                String baseUrl;
                try { baseUrl = normalizeBaseUrl(rawUrl); }
                catch (TtsException e) { continue; }
                if (OFFICIAL_BASE_URL.equals(baseUrl) || custom.containsKey(id)) continue;
                String name = cleanName(item.path("name").asString(""));
                String modelId = item.path("modelId").asString("").strip();
                custom.put(id, buildCustomEndpoint(id, baseUrl, name, modelId));
            }
        } catch (Exception e) {
            LoggerFactory.getLogger(getClass()).warn("读取自定义火山上游列表失败，已忽略损坏配置", e);
        }
    }

    private Endpoint buildCustomEndpoint(String id, String baseUrl, String name, String modelId) throws IOException {
        var creds = new VolcengineCredentials(Path.of(props.outputDir(), ".credentials", "volcengine-" + id + ".key"), "", true);
        var catalog = new VolcengineSpeakerCatalog(props, id, baseUrl, creds, json, detected -> updateModelId(id, detected));
        return new Endpoint(id, baseUrl, name.isEmpty() ? defaultLabel(baseUrl) : name, false, modelId, null, creds, catalog);
    }

    private synchronized void persist() {
        if (configFile == null) return;
        var entries = new ArrayList<SavedEntry>();
        custom.values().forEach(ep -> entries.add(new SavedEntry(ep.id(), ep.baseUrl(), ep.name(), ep.modelId())));
        try {
            var dir = Files.createDirectories(configFile.getParent());
            var tmp = Files.createTempFile(dir, ".volc-endpoints-", ".tmp");
            try {
                Files.writeString(tmp, json.writeValueAsString(entries));
                Files.move(tmp, configFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new TtsException(500, "无法保存火山上游列表，请检查视频服务的文件权限");
        }
    }

    public Endpoint official() { return official; }

    public synchronized List<Endpoint> all() {
        var list = new ArrayList<Endpoint>(1 + custom.size());
        list.add(official);
        list.addAll(custom.values());
        return List.copyOf(list);
    }

    public synchronized Endpoint get(String id) {
        if (id == null || id.isBlank() || OFFICIAL_ID.equals(id.strip())) return official;
        Endpoint ep = custom.get(id.strip());
        if (ep == null) throw new TtsException(404, "未找到对应的火山上游配置：" + id);
        return ep;
    }

    public synchronized PresetRef resolvePreset(String preset) {
        if (preset == null || preset.isBlank()) return null;
        if (preset.startsWith(VolcengineTtsProvider.PREFIX)) {
            return new PresetRef(official, preset.substring(VolcengineTtsProvider.PREFIX.length()));
        }
        if (preset.startsWith(TtsPresets.VOLCENGINE_SCOPED)) {
            int colon = preset.indexOf(':', TtsPresets.VOLCENGINE_SCOPED.length());
            if (colon <= TtsPresets.VOLCENGINE_SCOPED.length()) return null;
            String epId = preset.substring(TtsPresets.VOLCENGINE_SCOPED.length(), colon);
            Endpoint ep = OFFICIAL_ID.equals(epId) ? official : custom.get(epId);
            if (ep == null) return null;
            return new PresetRef(ep, preset.substring(colon + 1));
        }
        return null;
    }

    public synchronized EndpointView add(String rawBaseUrl, String rawName) {
        if (props == null) throw new TtsException(500, "当前实例未启用多上游存储");
        String baseUrl = normalizeBaseUrl(rawBaseUrl);
        String name = cleanName(rawName);
        if (OFFICIAL_BASE_URL.equals(baseUrl)) return official.view();
        for (Endpoint existing : custom.values()) {
            if (existing.baseUrl().equals(baseUrl)) {
                if (!name.isEmpty() && !name.equals(existing.name())) {
                    existing.name = name;
                    persist();
                }
                return existing.view();
            }
        }
        String id = newId(baseUrl);
        String detectedModel = probeModelQuietly(baseUrl);
        try {
            Endpoint ep = buildCustomEndpoint(id, baseUrl, name, detectedModel);
            custom.put(id, ep);
            persist();
            return ep.view();
        } catch (IOException e) {
            throw new TtsException(500, "无法初始化自定义火山上游：" + e.getMessage());
        }
    }

    private String probeModelQuietly(String baseUrl) {
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NORMAL).build()) {
            return VolcengineSpeakerCatalog.probeRemoteModel(client, baseUrl, json);
        } catch (Exception ignored) {
            return null;
        }
    }

    public synchronized void updateModelId(String id, String modelId) {
        if (modelId == null || modelId.isBlank() || OFFICIAL_ID.equals(id)) return;
        Endpoint ep = custom.get(id);
        if (ep == null) return;
        String clean = modelId.strip();
        if (!clean.equals(ep.modelId)) {
            ep.modelId = clean;
            persist();
        }
    }

    public synchronized EndpointView rename(String id, String rawName) {
        return update(id, rawName, null);
    }

    public synchronized EndpointView updateBaseUrl(String id, String rawBaseUrl) {
        return update(id, null, rawBaseUrl);
    }

    public synchronized EndpointView update(String id, String rawName, String rawBaseUrl) {
        if (id == null || id.isBlank() || OFFICIAL_ID.equals(id.strip())) {
            throw new TtsException(400, rawBaseUrl != null ? "官方默认上游地址不可修改" : "官方默认上游名称不可修改");
        }
        if (rawName == null && rawBaseUrl == null) {
            throw new TtsException(400, "请提供要修改的名称或 Base URL");
        }
        Endpoint ep = custom.get(id.strip());
        if (ep == null) throw new TtsException(404, "未找到对应的火山上游配置：" + id);
        boolean changed = false;
        if (rawBaseUrl != null) {
            String newBaseUrl = normalizeBaseUrl(rawBaseUrl);
            if (OFFICIAL_BASE_URL.equals(newBaseUrl)) {
                throw new TtsException(400, "该地址与官方默认上游重复");
            }
            for (Endpoint other : custom.values()) {
                if (!other.id().equals(ep.id()) && other.baseUrl().equals(newBaseUrl)) {
                    throw new TtsException(409, "列表中已存在相同的上游 Base URL：" + newBaseUrl);
                }
            }
            if (!newBaseUrl.equals(ep.baseUrl)) {
                String oldDefault = defaultLabel(ep.baseUrl);
                ep.baseUrl = newBaseUrl;
                ep.catalog().setRemoteBaseUrl(newBaseUrl);
                if (rawName == null && oldDefault.equals(ep.name)) {
                    ep.name = defaultLabel(newBaseUrl);
                }
                ep.modelId = probeModelQuietly(newBaseUrl);
                changed = true;
            }
        }
        if (rawName != null) {
            String name = cleanName(rawName);
            String target = name.isEmpty() ? defaultLabel(ep.baseUrl()) : name;
            if (!target.equals(ep.name)) {
                ep.name = target;
                changed = true;
            }
        }
        if (changed) persist();
        return ep.view();
    }

    public synchronized List<EndpointView> delete(String id) {
        if (id == null || id.isBlank() || OFFICIAL_ID.equals(id.strip())) {
            throw new TtsException(400, "官方默认上游地址不可删除");
        }
        Endpoint removed = custom.remove(id.strip());
        if (removed == null) throw new TtsException(404, "未找到对应的火山上游配置：" + id);
        persist();
        try {
            removed.credentials().delete();
            removed.catalog().deleteFiles();
        } catch (IOException e) {
            LoggerFactory.getLogger(getClass()).warn("清理已删除上游 {} 的本地文件失败", id, e);
        }
        return views();
    }

    public synchronized List<EndpointView> views() {
        return all().stream().map(Endpoint::view).toList();
    }

    public synchronized List<ProbeGroup> probeGroups() {
        return all().stream().map(Endpoint::probeGroup).toList();
    }
}
