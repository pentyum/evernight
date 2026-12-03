package moe.pentyum.evernight.agent.media.tts;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 将接口的词级时间（秒）随对应录音一起写进标准 WAV 注释，重配或命中缓存时与音频保持一致。 */
final class SpeechTimeline {
    private SpeechTimeline() {}

    record Word(String word, double startTime, double endTime) {}

    static void collect(List<Word> words, JsonNode sentence) {
        if (sentence == null || !sentence.path("words").isArray()) return;
        for (JsonNode item : sentence.path("words")) {
            var start = item.path("startTime");
            var end = item.path("endTime");
            if (item.path("word").isString() && start.isNumber() && end.isNumber()) {
                words.add(new Word(item.path("word").asString(), start.asDouble(), end.asDouble()));
            }
        }
    }

    static byte[] wav(byte[] pcm, int rate, List<Word> words, JsonMapper json) {
        short[] samples = new short[pcm.length / 2];
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples);
        byte[] wav = PcmTempo.encode(samples, rate);
        if (words.isEmpty()) return wav;

        // RIFF LIST/INFO/ICMT, NUL-terminated UTF-8 JSON with even-byte padding.
        byte[] comment = json.writeValueAsBytes(Map.of("words", words));
        int size = comment.length + 1;
        int listSize = 12 + size + (size & 1);
        byte[] result = Arrays.copyOf(wav, wav.length + 8 + listSize);
        var buf = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(4, result.length - 8);
        buf.position(wav.length);
        buf.putInt(0x5453494c).putInt(listSize).putInt(0x4f464e49).putInt(0x544d4349).putInt(size).put(comment);
        return result;
    }
}
