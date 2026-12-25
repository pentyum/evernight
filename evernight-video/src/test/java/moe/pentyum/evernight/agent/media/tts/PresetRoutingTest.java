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
        assertEquals("volcengine", TtsProvider.providerForPreset("volcengine@abc12345:林尼"));
        assertEquals("melo", TtsProvider.providerForPreset("melo:default"));
        assertNull(TtsProvider.providerForPreset(""));
        assertEquals("Alice", TtsProvider.presetName("cosyvoice-local:Alice"));
        assertEquals("Alice", TtsProvider.presetName("volcengine:Alice"));
        assertEquals("林尼", TtsProvider.presetName("volcengine@abc12345:林尼"));
        assertEquals("melo:default", TtsProvider.presetName("melo:default"));
        assertTrue(new TtsProvider.Request("", "Alice", "Hello", 1, "1", "en-US").english());
    }

    @Test void volcengineBaseUrlNormalizationAndPrefixes() {
        assertEquals("volcengine:", VolcengineEndpoints.presetPrefix(null));
        assertEquals("volcengine:", VolcengineEndpoints.presetPrefix(VolcengineEndpoints.OFFICIAL_ID));
        assertEquals("volcengine@abc12345:", VolcengineEndpoints.presetPrefix("abc12345"));
        assertEquals("https://tts.example.com:8443",
                VolcengineEndpoints.normalizeBaseUrl("https://tts.example.com:8443/api/v3/text-to-speech/{voice_id}/streaming"));
        assertEquals("https://voice.cn-beijing.volces.com",
                VolcengineEndpoints.normalizeBaseUrl("https://voice.cn-beijing.volces.com:443/"));
        assertEquals("https://proxy.example.com/tts-prefix",
                VolcengineEndpoints.normalizeBaseUrl("https://proxy.example.com/tts-prefix/api/v3/tts/voices"));
        assertThrows(TtsException.class, () -> VolcengineEndpoints.normalizeBaseUrl(""));
        assertThrows(TtsException.class, () -> VolcengineEndpoints.normalizeBaseUrl("ftp://example.com"));
        assertThrows(TtsException.class, () -> VolcengineEndpoints.normalizeBaseUrl("https://user:pass@example.com"));
        assertThrows(TtsException.class, () -> VolcengineEndpoints.normalizeBaseUrl("https://example.com?token=1"));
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
