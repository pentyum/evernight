package moe.pentyum.evernight.agent.media.tts;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/** Management of local reference recordings and Qwen3 prompts, independent of the web framework. */
public final class VoiceLibrary {
    public record Entry(String preset, String name, String kind, String extension, String referenceText,
                        long createdAt, long size) {}
    public record File(String name, String contentType, byte[] bytes) {}

    private final LocalVoices audio;
    private final QwenVoices prompts;
    private final QwenTtsProvider qwen;

    VoiceLibrary(LocalVoices audio, QwenVoices prompts, QwenTtsProvider qwen) {
        this.audio = audio;
        this.prompts = prompts;
        this.qwen = qwen;
    }

    private static Entry entry(LocalVoices.Voice voice) {
        return new Entry(voice.preset(), voice.name(), "audio", voice.extension(), voice.referenceText(), voice.createdAt(), voice.size());
    }

    private static Entry entry(QwenVoices.Voice voice) {
        return new Entry(voice.preset(), voice.name(), "pt", "pt", voice.referenceText(), voice.createdAt(), voice.size());
    }

    public List<Entry> list() {
        return Stream.concat(prompts.list().stream().map(VoiceLibrary::entry), audio.list().stream().map(VoiceLibrary::entry))
                .sorted(Comparator.comparingLong(Entry::createdAt).reversed().thenComparing(Entry::preset)).toList();
    }

    public static void checkUploadSize(long bytes) {
        if (bytes <= 0 || bytes > QwenVoices.MAX_BYTES) throw new TtsException(400, "文件为空或超过 32 MB");
    }

    public Entry upload(String name, byte[] bytes, String filename, String referenceText) {
        checkUploadSize(bytes.length);
        return filename.toLowerCase(Locale.ROOT).endsWith(".pt") ? entry(qwen.importVoice(name, bytes))
                : entry(audio.save(name, bytes, filename, referenceText));
    }

    public Entry cloneVoice(String endpoint, String name, byte[] bytes, String filename, String referenceText, boolean xVectorOnly) {
        checkUploadSize(bytes.length);
        String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        try {
            return entry(qwen.cloneVoice(endpoint, name, bytes, extension, referenceText, xVectorOnly));
        } catch (IOException e) {
            throw new TtsException(502, "Qwen3 音色克隆失败：" + TtsException.message(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TtsException(503, "音色克隆已中断");
        }
    }

    public Entry reference(String preset, String text) {
        return entry(audio.reference(preset, text));
    }

    public File file(String preset, boolean preview) {
        if (preset.startsWith(QwenVoices.PREFIX)) {
            if (preview) throw new TtsException(400, "该音色没有可试听的参考音频");
            var asset = prompts.asset(preset);
            return new File(asset.voice().name() + ".pt", "application/octet-stream", asset.bytes());
        }
        var asset = audio.asset(preset);
        String extension = asset.voice().extension();
        String type = preview ? switch (extension) {
            case "mp3" -> "audio/mpeg";
            case "ogg", "opus" -> "audio/ogg";
            case "m4a" -> "audio/mp4";
            case "wav", "flac", "aac" -> "audio/" + extension;
            default -> throw new TtsException(400, "不支持的参考音频格式");
        } : "application/octet-stream";
        return new File(asset.voice().name() + "." + extension, type, asset.bytes());
    }

    public void delete(String preset) {
        if (preset.startsWith(QwenVoices.PREFIX)) qwen.deleteVoice(preset);
        else audio.delete(preset);
    }
}
