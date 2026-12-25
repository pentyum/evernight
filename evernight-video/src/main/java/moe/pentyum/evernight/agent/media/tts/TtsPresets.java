package moe.pentyum.evernight.agent.media.tts;

import java.util.List;

/** Built-in wire names. Registered providers can claim other presets via ownsPreset. */
public final class TtsPresets {
    public static final String INDEX_LOCAL = "index-local:", COSY_LOCAL = "cosyvoice-local:", BREEZE = "breeze:";
    public static final String QWEN = "qwen3:", COSY = "cosyvoice:", VOLCENGINE = "volcengine:";
    public static final String VOLCENGINE_SCOPED = "volcengine@";
    public static final String MELO = "melo:default";

    private record Backend(String id, String label, List<String> prefixes) {}
    private static final List<Backend> BUILTINS = List.of(
            new Backend(TtsProvider.INDEX_TTS, "IndexTTS", List.of(INDEX_LOCAL)),
            new Backend(TtsProvider.QWEN3_TTS, "Qwen3-TTS", List.of(QWEN)),
            new Backend(TtsProvider.COSYVOICE, "CosyVoice", List.of(COSY, COSY_LOCAL)),
            new Backend(TtsProvider.BREEZE_TTS, "Breeze-TTS", List.of(BREEZE)),
            new Backend(TtsProvider.VOLCENGINE, "火山引擎 · 豆包语音 3.0 API", List.of(VOLCENGINE, VOLCENGINE_SCOPED)),
            new Backend("melo", "MeloTTS", List.of()));

    private TtsPresets() {}

    private static String owner(String preset) {
        if (MELO.equals(preset)) return "melo";
        if (preset != null) {
            for (Backend backend : BUILTINS) {
                for (String prefix : backend.prefixes()) {
                    if (prefix.equals(VOLCENGINE_SCOPED)) {
                        if (preset.startsWith(VOLCENGINE_SCOPED) && preset.indexOf(':') > VOLCENGINE_SCOPED.length()) return backend.id();
                    } else if (preset.startsWith(prefix)) return backend.id();
                }
            }
        }
        return null;
    }

    static boolean owns(String id, String preset) {
        return id.equals(owner(preset));
    }

    static String provider(String preset) {
        if (preset == null || preset.isBlank()) return null;
        String owner = owner(preset);
        return owner == null ? TtsProvider.INDEX_TTS : owner;
    }

    static String label(String id) {
        if (id == null) return "—";
        for (Backend b : BUILTINS) if (b.id().equals(id)) return b.label();
        return id;
    }

    static String name(String preset) {
        if (preset == null || MELO.equals(preset)) return preset;
        return owner(preset) != null || preset.startsWith("audio:")
                ? preset.substring(preset.indexOf(':') + 1) : preset;
    }
}
