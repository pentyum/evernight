package moe.pentyum.evernight.agent.media.tts;

import org.slf4j.LoggerFactory;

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
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 火山官方公开的 TTS 3.0 目录，以及服务器自行配置的音色。 */
public final class VolcengineSpeakerCatalog {
    private static final URI SOURCE = URI.create("https://docs.volcengine.com/docs/zh/doubao-voice/voice-list-3-0-1.md");
    private final Path cache;
    private final Path hiddenFile;
    private final List<String> preferred;
    private volatile Map<String, Boolean> visibilityOverrides;
    private final VolcengineVoices config;
    private record Inventory(Map<String, VolcengineVoices.Voice> presets, Set<String> defaultVisible) {
        boolean visible(String id, Map<String, Boolean> overrides) {
            return overrides.getOrDefault(id, defaultVisible.contains(id));
        }
    }
    private volatile Inventory inventory;

    public VolcengineSpeakerCatalog(TtsConfig props, VolcengineVoices config) throws IOException {
        this.cache = Path.of(props.cacheDir(), "volcengine-3-speakers.tsv");
        this.config = config;
        this.hiddenFile = Path.of(props.outputDir(), ".settings", "volcengine-hidden.txt");
        var overrides = new TreeMap<String, Boolean>();
        if (Files.exists(hiddenFile)) {
            for (String line : Files.readAllLines(hiddenFile)) {
                // Earlier files contain only unprefixed IDs explicitly hidden by the user.
                if (line.startsWith("+\t")) overrides.put(line.substring(2), true);
                else if (!line.isBlank()) overrides.put(line, false);
            }
        }
        visibilityOverrides = Map.copyOf(overrides);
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

    Map<String, VolcengineVoices.Voice> presets() { return inventory.presets(); }

    public record Entry(String id, String name, String language, boolean hidden) {}
    public record View(boolean publicVoices, List<Entry> voices) {}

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
        return new View(config.includePublicVoices(), current.presets().values().stream().map(v ->
                new Entry(v.id(), v.name(), v.primaryLanguage(), !current.visible(v.id(), overrides))).toList());
    }

    public synchronized View setHidden(List<String> ids, boolean hide) {
        if (ids == null || ids.isEmpty()) throw new TtsException(400, "请选择要更新的音色");
        var updated = new TreeMap<>(visibilityOverrides);
        for (String id : ids) {
            if (!inventory.presets().containsKey(VolcengineTtsProvider.PREFIX + id)) throw new TtsException(400, "音色目录已变更，请刷新");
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

    private Inventory merge(Map<String, VolcengineVoices.Voice> published) {
        var result = new LinkedHashMap<>(config.byPreset());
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
        published.forEach((id, voice) -> result.putIfAbsent(VolcengineTtsProvider.PREFIX + id, voice));
        // Explicitly configured voices are opt-ins. Fill remaining public slots from the shortlist.
        var candidates = new LinkedHashSet<>(preferred);
        candidates.addAll(published.keySet());
        var counts = new HashMap<String, Integer>();
        for (String id : candidates) {
            if (!published.containsKey(id)) continue;
            String lang = result.get(VolcengineTtsProvider.PREFIX + id).languageCode();
            if ((lang.equals("zh-CN") || lang.equals("en")) && counts.getOrDefault(lang, 0) < 20) {
                counts.merge(lang, 1, Integer::sum);
                defaults.add(id);
            }
        }
        return new Inventory(Collections.unmodifiableMap(result), Set.copyOf(defaults));
    }

    public synchronized View refresh() {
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
