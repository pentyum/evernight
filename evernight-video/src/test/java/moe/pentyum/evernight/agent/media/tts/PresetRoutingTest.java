package moe.pentyum.evernight.agent.media.tts;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class PresetRoutingTest {
    @Test void builtinsAndFallbackRemainCompatible() {
        assertEquals("index-tts", TtsProvider.providerForPreset("Alice"));
        assertEquals("index-tts", TtsProvider.providerForPreset("index-local:Alice"));
        assertEquals("qwen3-tts", TtsProvider.providerForPreset("qwen3:Alice"));
        assertEquals("cosyvoice", TtsProvider.providerForPreset("cosyvoice-local:Alice"));
        assertEquals("breeze-tts", TtsProvider.providerForPreset("breeze:Alice"));
        assertEquals("volcengine", TtsProvider.providerForPreset("volcengine:Alice"));
        assertEquals("melo", TtsProvider.providerForPreset("melo:default"));
        assertNull(TtsProvider.providerForPreset(""));
        assertEquals("Alice", TtsProvider.presetName("cosyvoice-local:Alice"));
        assertEquals("melo:default", TtsProvider.presetName("melo:default"));
        assertTrue(new TtsProvider.Request("", "Alice", "Hello", 1, "1", "en-US").english());
    }

    @Test void remoteIndexPresetsIntentionallyShareCacheAcrossServers() {
        var provider = new IndexTtsProvider(new TtsConfig.Paths("", ".", ".", "ffmpeg"), JsonMapper.builder().build());
        var a = new TtsProvider.Request("http://localhost:8001", "Anna", "大家好", 1, "1");
        var b = new TtsProvider.Request("http://localhost:8002", "Anna", "大家好", 1, "1");
        assertEquals(provider.cacheIdentity(a), provider.cacheIdentity(b));
        assertEquals("Anna", provider.cacheIdentity(a));
        assertThrows(IllegalStateException.class, () -> TtsDetector.index(List.of(provider, provider)));
    }
}
