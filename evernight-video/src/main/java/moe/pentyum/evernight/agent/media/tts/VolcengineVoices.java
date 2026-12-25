package moe.pentyum.evernight.agent.media.tts;


import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 服务端配置的火山引擎音色。预设使用稳定的 speaker ID，显示名可调整。 */
public record VolcengineVoices(List<Voice> voices, Boolean includePublicVoices) {
    public VolcengineVoices(List<Voice> voices) { this(voices, null); }

    public VolcengineVoices {
        voices = voices == null ? List.of() : List.copyOf(voices);
        if (includePublicVoices == null) includePublicVoices = voices.isEmpty();
    }

    static boolean publicId(String id) { return id.matches("[A-Za-z0-9_-]+"); }

    static boolean safeCustomId(String id) {
        return !id.isEmpty() && id.length() <= 128 && !id.equals(".") && !id.equals("..")
                && id.chars().noneMatch(c -> c < 32 || c == 127 || c == '/' || c == '\\');
    }

    public record Voice(String id, String name, boolean cloned, String model, String language) {
        public Voice(String id, String name, boolean cloned, String model) { this(id, name, cloned, model, null); }

        public Voice {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("火山引擎音色缺少 speaker ID");
            id = id.strip();
            name = name == null || name.isBlank() ? id : name.strip();
            model = model == null || model.isBlank() ? null : model.strip();
            language = language == null || language.isBlank() ? null
                    : "*".equals(language.strip()) ? "*" : TtsProvider.language(language);
            if (!safeCustomId(id)) throw new IllegalArgumentException("无效的火山音色 ID");
            if (!cloned && !publicId(id)) throw new IllegalArgumentException("请替换为豆包 3.0 官方预置音色 ID：" + id);
            if (model != null && !cloned && !VolcengineTtsProvider.MODEL.equals(model)) throw new IllegalArgumentException("请使用豆包 3.0 模型：" + id);
        }

        String languageCode() {
            return language == null ? "" : language;
        }

        String primaryLanguage() {
            return switch (languageCode()) {
                case "zh-CN" -> "中文";
                case "en" -> "英语";
                case "*" -> "多语种";
                default -> cloned ? "自定义" : "其他";
            };
        }

    }

    Map<String, Voice> byPreset() {
        return byPreset(VolcengineTtsProvider.PREFIX);
    }

    Map<String, Voice> byPreset(String prefix) {
        Map<String, Voice> result = new LinkedHashMap<>();
        for (Voice voice : voices) {
            if (result.put(prefix + voice.id(), voice) != null) {
                throw new IllegalArgumentException("火山引擎音色 ID 重复：" + voice.id());
            }
        }
        return result;
    }
}
