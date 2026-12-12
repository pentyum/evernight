package moe.pentyum.evernight.agent.media.tts;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/** 视频服务器持久保存的 Qwen3 克隆音色；PT 按内容存储，改音色会改变配音缓存标识。 */
public class QwenVoices {
    public static final String PREFIX = TtsPresets.QWEN;
    public static final long MAX_BYTES = 32L << 20;
    private final Path dir;
    private final JsonMapper json;

    public record Voice(String preset, String name, String digest, String referenceText, boolean xVectorOnly,
                        long createdAt, long size) { }
    public record Asset(Voice voice, byte[] bytes) { }

    public QwenVoices(TtsConfig props, JsonMapper json) {
        this.dir = Path.of(props.outputDir()).resolve("qwen3-voices").toAbsolutePath().normalize();
        this.json = json;
    }

    public String directory() { return dir.toString(); }

    public synchronized List<Voice> list() {
        if (!Files.isDirectory(dir)) return List.of();
        try (var files = Files.list(dir)) {
            List<Voice> voices = new ArrayList<>();
            for (Path file : files.filter(p -> p.getFileName().toString().endsWith(".json")).toList()) {
                Voice voice = read(file);
                if (Files.isRegularFile(assetPath(voice.digest()))) voices.add(voice);
            }
            voices.sort(Comparator.comparingLong(Voice::createdAt).reversed());
            return List.copyOf(voices);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public static String name(String value) {
        String name = value == null ? "" : value.strip();
        if (name.isEmpty() || name.length() > 64 || name.matches(".*[\\p{Cntrl}].*"))
            throw new TtsException(400, "音色名称需为 1～64 个字符，不能包含控制字符");
        return name;
    }

    public synchronized Voice save(String value, byte[] pt, String referenceText, boolean xVectorOnly, boolean replace) {
        String name = name(value);
        Path metadata = metadata(name);
        if (!replace && Files.exists(metadata)) throw new TtsException(409, "音色「" + name + "」已存在，请换一个名称");
        // 官方 torch.save 使用 ZIP 容器；这里只检查容器，实际音色结构由远端 weights_only=True 加载并校验。
        if (pt.length < 4 || pt.length > MAX_BYTES || pt[0] != 'P' || pt[1] != 'K')
            throw new TtsException(400, "不是有效的 Qwen3-TTS .pt 文件，或文件超过 32 MB");
        String digest = digest(pt);
        Voice voice = new Voice(PREFIX + name, name, digest, referenceText == null ? "" : referenceText,
                xVectorOnly, System.currentTimeMillis(), pt.length);
        try {
            Files.createDirectories(dir.resolve("assets"));
            write(assetPath(digest), pt);
            write(metadata, json.writeValueAsBytes(voice));
            return voice;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public synchronized Voice get(String preset) {
        if (preset == null || !preset.startsWith(PREFIX)) throw new TtsException(400, "无效的 Qwen3 音色");
        Path file = metadata(name(preset.substring(PREFIX.length())));
        if (!Files.isRegularFile(file)) throw new TtsException(404, "Qwen3 音色不存在：" + preset.substring(PREFIX.length()));
        Voice voice = read(file);
        if (!voice.preset().equals(preset) || !Files.isRegularFile(assetPath(voice.digest())))
            throw new TtsException(404, "Qwen3 音色文件不存在，请重新导入");
        return voice;
    }

    public synchronized Asset asset(String preset) {
        Voice voice = get(preset);
        try { return new Asset(voice, Files.readAllBytes(assetPath(voice.digest()))); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public synchronized void delete(String preset) {
        Voice voice = get(preset);
        try {
            Files.delete(metadata(voice.name()));
            if (list().stream().noneMatch(v -> v.digest().equals(voice.digest()))) Files.deleteIfExists(assetPath(voice.digest()));
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private Voice read(Path path) {
        try { return json.readValue(Files.readString(path), Voice.class); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private Path metadata(String name) { return dir.resolve(digest(name.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + ".json"); }
    private Path assetPath(String digest) {
        if (digest == null || !digest.matches("[0-9a-f]{64}")) throw new TtsException(400, "音色文件摘要无效");
        return dir.resolve("assets").resolve(digest + ".pt");
    }

    private static void write(Path target, byte[] bytes) throws IOException {
        Path tmp = Files.createTempFile(target.getParent(), ".voice-", ".tmp");
        try {
            Files.write(tmp, bytes);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally { Files.deleteIfExists(tmp); }
    }

    private static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
