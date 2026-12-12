package moe.pentyum.evernight.agent.media.tts;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/** 视频服务器保存的参考音频，供多个 TTS 共用；Qwen3 的 PT 继续由 QwenVoices 保存。 */
public class LocalVoices {
    public static final String AUDIO = "audio:", INDEX = TtsPresets.INDEX_LOCAL, COSY = TtsPresets.COSY_LOCAL, BREEZE = TtsPresets.BREEZE;
    public record Voice(String preset, String name, String digest, String extension, String referenceText, long createdAt, long size) { }
    public record Asset(Voice voice, byte[] bytes) { }
    public record Settings(boolean indexTts, boolean cosyVoice) { }
    private final Path dir;
    private final JsonMapper json;

    public LocalVoices(TtsConfig props, JsonMapper json) {
        dir = Path.of(props.outputDir()).resolve("local-voices").toAbsolutePath().normalize();
        this.json = json;
    }

    public String directory() { return dir.toString(); }
    public static boolean audioPreset(String preset) {
        return preset != null && (preset.startsWith(AUDIO) || preset.startsWith(INDEX) || preset.startsWith(COSY) || preset.startsWith(BREEZE));
    }
    public static String prefix(String provider) {
        return switch (provider) {
            case TtsProvider.INDEX_TTS -> INDEX;
            case TtsProvider.COSYVOICE -> COSY;
            case TtsProvider.BREEZE_TTS -> BREEZE;
            default -> throw new TtsException(400, "这个配音实现不支持本地参考音频");
        };
    }
    private static String nameOf(String preset) {
        if (!audioPreset(preset)) throw new TtsException(400, "无效的本地音频音色");
        return QwenVoices.name(preset.substring(preset.indexOf(':') + 1));
    }
    public synchronized Settings settings() {
        Path file = dir.resolve("settings.json");
        try { return Files.isRegularFile(file) ? json.readValue(Files.readString(file), Settings.class) : new Settings(false, false); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public synchronized Settings settings(Settings value) {
        if (value == null) throw new TtsException(400, "缺少显示设置");
        try { Files.createDirectories(dir); write(dir.resolve("settings.json"), json.writeValueAsBytes(value)); return value; }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public synchronized List<Voice> list() {
        Path metadata = dir.resolve("metadata");
        if (!Files.isDirectory(metadata)) return List.of();
        try (var files = Files.list(metadata)) {
            List<Voice> result = new ArrayList<>();
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".json")).toList()) {
                Voice voice = json.readValue(Files.readString(file), Voice.class);
                if (Files.isRegularFile(assetPath(voice))) result.add(voice);
            }
            result.sort(Comparator.comparingLong(Voice::createdAt).reversed());
            return List.copyOf(result);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public synchronized List<String> presets(String provider) {
        Settings settings = settings();
        if (TtsProvider.INDEX_TTS.equals(provider) && !settings.indexTts()
                || TtsProvider.COSYVOICE.equals(provider) && !settings.cosyVoice()) return List.of();
        return list().stream().map(v -> prefix(provider) + v.name()).toList();
    }
    public synchronized Voice save(String value, byte[] bytes, String fileName, String referenceText) {
        String name = QwenVoices.name(value);
        if (Files.exists(metadata(name))) throw new TtsException(409, "本地音频「" + name + "」已存在");
        String extension = fileName == null ? "" : fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (!List.of("wav", "mp3", "flac", "ogg", "m4a", "aac", "opus").contains(extension)
                || bytes.length < 4 || bytes.length > QwenVoices.MAX_BYTES) throw new TtsException(400, "请选择不超过 32 MB 的参考音频");
        String magic = new String(bytes, 0, 4, StandardCharsets.ISO_8859_1);
        boolean audio = magic.equals("RIFF") || magic.equals("fLaC") || magic.equals("OggS") || magic.startsWith("ID3")
                || (bytes[0] & 255) == 255 && (bytes[1] & 224) == 224
                || bytes.length >= 12 && new String(bytes, 4, 4, StandardCharsets.ISO_8859_1).equals("ftyp");
        if (!audio) throw new TtsException(400, "文件内容不是支持的参考音频");
        Voice voice = new Voice(AUDIO + name, name, digest(bytes), extension, text(referenceText), System.currentTimeMillis(), bytes.length);
        try {
            Files.createDirectories(dir.resolve("metadata")); Files.createDirectories(dir.resolve("assets"));
            write(assetPath(voice), bytes); write(metadata(name), json.writeValueAsBytes(voice));
            return voice;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public synchronized Voice get(String preset) {
        Path file = metadata(nameOf(preset));
        if (!Files.isRegularFile(file)) throw new TtsException(404, "本地音频音色不存在");
        try {
            Voice voice = json.readValue(Files.readString(file), Voice.class);
            if (!voice.name().equals(nameOf(preset)) || !Files.isRegularFile(assetPath(voice))) throw new TtsException(404, "本地参考音频文件不存在");
            return voice;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public synchronized Asset asset(String preset) {
        Voice voice = get(preset);
        try { return new Asset(voice, Files.readAllBytes(assetPath(voice))); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public synchronized Voice reference(String preset, String referenceText) {
        Voice v = get(preset);
        Voice updated = new Voice(v.preset(), v.name(), v.digest(), v.extension(), text(referenceText), v.createdAt(), v.size());
        try { write(metadata(v.name()), json.writeValueAsBytes(updated)); return updated; }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public synchronized void delete(String preset) {
        Voice v = get(preset);
        try {
            Files.delete(metadata(v.name()));
            if (list().stream().noneMatch(other -> assetPath(other).equals(assetPath(v)))) Files.deleteIfExists(assetPath(v));
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    public synchronized String cacheIdentity(String preset) {
        Voice v = get(preset);
        return v.digest() + "\u0001" + v.referenceText();
    }
    private static String text(String text) {
        String value = text == null ? "" : text.strip();
        if (value.length() > 2000) throw new TtsException(400, "参考文本最多 2000 字");
        return value;
    }
    private Path metadata(String name) { return dir.resolve("metadata").resolve(digest(name.getBytes(StandardCharsets.UTF_8)) + ".json"); }
    private Path assetPath(Voice voice) {
        if (!voice.digest().matches("[0-9a-f]{64}") || !voice.extension().matches("[a-z0-9]+")) throw new TtsException(400, "本地音色文件信息无效");
        return dir.resolve("assets").resolve(voice.digest() + "." + voice.extension());
    }
    private static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static void write(Path target, byte[] bytes) throws IOException {
        Path tmp = Files.createTempFile(target.getParent(), ".voice-", ".tmp");
        try { Files.write(tmp, bytes); Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
        finally { Files.deleteIfExists(tmp); }
    }
}
