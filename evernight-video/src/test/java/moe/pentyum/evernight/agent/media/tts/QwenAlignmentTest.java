package moe.pentyum.evernight.agent.media.tts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class QwenAlignmentTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void alignmentIsInFinalSecondsAndLeavesAudioSamplesIntact() throws Exception {
        var wav = PcmTempo.stretch(PcmTempo.encode(new short[16000], 16000), 1.5);
        var timeline = json.readTree("""
                {"words":[{"word":"星","startTime":1.08,"endTime":1.44}]}""");
        var result = SpeechTimeline.fromAlignment(wav, timeline, json);
        assertArrayEquals(Arrays.copyOfRange(wav, 8, wav.length), Arrays.copyOfRange(result, 8, wav.length));
        assertEquals(1.5, Wav.decode(result).seconds());
        var metadata = new String(result, wav.length, result.length - wav.length, StandardCharsets.UTF_8);
        assertTrue(metadata.contains("ICMT"));
        assertTrue(metadata.contains("\"startTime\":1.08"));
    }

    @Test void rejectPartialOrOutOfRangeTimeline() throws Exception {
        var wav = PcmTempo.encode(new short[16000], 16000);
        for (String words : new String[]{"[]", "[{}]", "[{\"word\":\"星\",\"startTime\":0.2,\"endTime\":3}]"}) {
            var response = json.readTree("{\"words\":" + words + "}");
            assertThrows(IOException.class, () -> SpeechTimeline.fromAlignment(wav, response, json));
        }
    }
}
