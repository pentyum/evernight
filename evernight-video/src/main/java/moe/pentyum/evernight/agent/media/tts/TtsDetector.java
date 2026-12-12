package moe.pentyum.evernight.agent.media.tts;

import java.util.Comparator;
import java.util.List;

/** Detect the endpoint protocol among the providers registered by the application. */
public record TtsDetector(List<TtsProvider> providers) {
    public TtsDetector {
        providers = providers.stream().sorted(Comparator.comparingInt(TtsProvider::detectionOrder)
                .thenComparing(TtsProvider::id)).toList();
    }

    public static java.util.Map<String, TtsProvider> index(List<TtsProvider> providers) {
        return providers.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                TtsProvider::id, java.util.function.Function.identity()));
    }

    /** Explicit ownership takes precedence over the historical unprefixed IndexTTS fallback. */
    public String providerIdForPreset(String preset) {
        if (preset != null && !preset.isBlank()) {
            for (var provider : providers) if (provider.ownsPreset(preset)) return provider.id();
        }
        return TtsProvider.providerForPreset(preset);
    }

    public TtsProvider.Info probe(String endpoint) {
        for (TtsProvider provider : providers) {
            var match = provider.detect(endpoint);
            if (match != null) return match.withProvider(provider.id());
        }
        // The IndexTTS probe checks its preset and synthesis APIs before declaring compatibility.
        var index = providers.stream().filter(provider -> TtsProvider.INDEX_TTS.equals(provider.id())).findFirst()
                .orElseThrow(() -> new TtsException(400, "未知的配音后端：" + TtsProvider.INDEX_TTS));
        return index.probe(endpoint).withProvider(index.id());
    }
}
