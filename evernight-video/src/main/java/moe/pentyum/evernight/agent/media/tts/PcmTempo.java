package moe.pentyum.evernight.agent.media.tts;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 短窗波形对齐与交叠，调整豆包 / Qwen3 原速配音的时长，保持语音音高，无需 FFmpeg。 */
public final class PcmTempo {
    private PcmTempo() { }

    public static byte[] stretch(byte[] wav, double factor) {
        if (factor == 1) return wav;
        if (!Double.isFinite(factor) || factor < .5 || factor > 2) throw new IllegalArgumentException("无效的时长系数");
        var clip = Wav.decode(wav);
        short[] input = clip.samples();
        int rate = clip.sampleRate(), hop = Math.max(16, rate * 15 / 1000), window = hop * 2;
        int length = (int) Math.round(input.length * factor);
        short[] output = new short[length];
        if (input.length < window) {
            // 短于 30 ms 的片段无法稳定估计波形；不会用于实际长台词。
            for (int i = 0; i < length; i++) output[i] = input[Math.min(input.length - 1, (int) (i / factor))];
            return encode(output, rate);
        }
        System.arraycopy(input, 0, output, 0, Math.min(window, length));
        int previous = 0, seek = Math.max(2, rate * 5 / 1000);
        for (int out = hop; out < length; out += hop) {
            int expected = (int) Math.round(out / factor);
            int low = Math.max(previous + 1, expected - seek), high = Math.min(input.length - window, expected + seek);
            int best = Math.max(0, Math.min(input.length - window, expected));
            double score = -Double.MAX_VALUE;
            for (int candidate = low; candidate <= high; candidate += 2) {
                double dot = 0, energy = 1;
                for (int k = 0; k < hop && out + k < length; k += 4) {
                    double sample = input[candidate + k];
                    dot += output[out + k] * sample;
                    energy += sample * sample;
                }
                double similarity = dot / Math.sqrt(energy);
                if (similarity > score) { score = similarity; best = candidate; }
            }
            previous = best;
            for (int k = 0; k < window && out + k < length; k++) {
                double weight = k < hop ? k / (double) hop : 1;
                output[out + k] = (short) Math.round(output[out + k] * (1 - weight) + input[best + k] * weight);
            }
        }
        return encode(output, rate);
    }

    public static byte[] encode(short[] samples, int rate) {
        ByteBuffer b = ByteBuffer.allocate(44 + samples.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x46464952).putInt(b.capacity() - 8).putInt(0x45564157);
        b.putInt(0x20746d66).putInt(16).putShort((short) 1).putShort((short) 1);
        b.putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16);
        b.putInt(0x61746164).putInt(samples.length * 2);
        for (short sample : samples) b.putShort(sample);
        return b.array();
    }
}
