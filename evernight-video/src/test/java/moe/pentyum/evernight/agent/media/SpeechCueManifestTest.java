package moe.pentyum.evernight.agent.media;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SpeechCueManifestTest {
    @TempDir Path temp;

    @Test void nativeWordTimesSurviveResamplingAndReuseOfTheFinishedWav() throws Exception {
        var json = JsonMapper.builder().build();
        var words = List.of(Map.of("word","看","startTime",0.1,"endTime",0.4),
                            Map.of("word","7","startTime",0.57,"endTime",0.8));
        byte[] comment = json.writeValueAsBytes(Map.of("words", words));
        int padded = (comment.length + 2) & ~1;
        int size = 44 + 48000 + 20 + padded;
        var wav = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        wav.putInt(0x46464952).putInt(size - 8).putInt(0x45564157);
        wav.putInt(0x20746d66).putInt(16).putShort((short)1).putShort((short)1).putInt(24000)
                .putInt(48000).putShort((short)2).putShort((short)16);
        wav.putInt(0x61746164).putInt(48000);
        wav.position(44 + 48000);
        wav.putInt(0x5453494c).putInt(12 + padded).putInt(0x4f464e49).putInt(0x544d4349)
                .putInt(comment.length + 1).put(comment);
        Path normalized = temp.resolve("44100.wav");
        SpeechManifest.writePcm(wav.array(), "ffmpeg", normalized);
        Path cached = Files.copy(normalized, temp.resolve("cached.wav"));
        Path manifest = temp.resolve("manifest.json"), result = temp.resolve("result.json");
        Files.writeString(manifest, json.writeValueAsString(List.of(Map.of(
                "wav",cached.toString(),"text","看＃7。","offsets",List.of(2)))));
        MediaTool.main(new String[]{"speech-cues",manifest.toString(),result.toString()});
        var timeline = json.readTree(Files.readString(result)).get(0);
        assertEquals("alignment", timeline.get("source").asString());
        assertEquals(0.57, timeline.get("seconds").get(0).asDouble(), 1e-6);
    }
}
