package moe.pentyum.evernight.agent.media.tts;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 最小化的 WAV 解码：校验 TTS 返回的是合法音频并取得时长（解码、切分与编码都在浏览器里做）。 */
public final class Wav {

    private Wav() {
    }

    /** 单声道 16 位 PCM 片段。 */
    public record Clip(short[] samples, int sampleRate) {
        public double seconds() {
            return samples.length / (double) sampleRate;
        }
    }

    /** 解析 RIFF/WAVE：支持 8/16/24/32 位整型与 32 位浮点，多声道混为单声道。 */
    public static Clip decode(byte[] data) {
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (data.length < 12 || b.getInt(0) != 0x46464952 || b.getInt(8) != 0x45564157) {
            throw new IllegalArgumentException("不是 WAV 文件");
        }
        int pos = 12;
        int format = 0;
        int channels = 0;
        int rate = 0;
        int bits = 0;
        while (pos + 8 <= data.length) {
            int id = b.getInt(pos);
            int size = b.getInt(pos + 4);
            int body = pos + 8;
            if (id == 0x20746d66) {           // "fmt "
                format = b.getShort(body) & 0xffff;
                channels = b.getShort(body + 2);
                rate = b.getInt(body + 4);
                bits = b.getShort(body + 14);
                if (format == 0xfffe && size >= 26) {   // WAVE_FORMAT_EXTENSIBLE：子格式 GUID 的前两字节
                    format = b.getShort(body + 24) & 0xffff;
                }
            } else if (id == 0x61746164) {    // "data"
                if (rate <= 0 || channels <= 0) {
                    throw new IllegalArgumentException("WAV 缺少 fmt 块");
                }
                int len = size < 0 || body + size > data.length ? data.length - body : size;
                return new Clip(toMono(b, body, len, format, channels, bits), rate);
            }
            pos = body + size + (size & 1);
        }
        throw new IllegalArgumentException("WAV 缺少 data 块");
    }

    private static short[] toMono(ByteBuffer b, int off, int len, int format, int channels, int bits) {
        int bytes = bits / 8;
        if (bytes == 0 || !(format == 1 || format == 3)) {
            throw new IllegalArgumentException("不支持的 WAV 编码 format=" + format + " bits=" + bits);
        }
        int frames = len / (bytes * channels);
        if (frames == 0) throw new IllegalArgumentException("WAV 没有有效音频样本");
        short[] out = new short[frames];
        for (int i = 0; i < frames; i++) {
            double sum = 0;
            for (int c = 0; c < channels; c++) {
                int p = off + (i * channels + c) * bytes;
                double v;
                if (format == 3) {
                    v = bytes == 8 ? b.getDouble(p) : b.getFloat(p);
                } else {
                    v = switch (bytes) {
                        case 1 -> ((b.get(p) & 0xff) - 128) / 128.0;
                        case 2 -> b.getShort(p) / 32768.0;
                        case 3 -> ((b.get(p) & 0xff) | (b.get(p + 1) & 0xff) << 8 | b.get(p + 2) << 16) / 8388608.0;
                        default -> b.getInt(p) / 2147483648.0;
                    };
                }
                sum += v;
            }
            out[i] = clamp(sum / channels);
        }
        return out;
    }

    private static short clamp(double v) {
        return (short) Math.max(-32768, Math.min(32767, Math.round(v * 32767)));
    }
}
