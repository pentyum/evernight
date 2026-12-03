package moe.pentyum.evernight.agent.media.tts;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PcmTempoTest {
    @Test
    void adjustsDurationWhilePreservingToneFrequency() {
        int rate = 24000;
        short[] tone = new short[rate * 2];
        for (int i = 0; i < tone.length; i++) tone[i] = (short) (12000 * Math.sin(2 * Math.PI * 200 * i / rate));
        byte[] original = PcmTempo.encode(tone, rate);
        assertSame(original, PcmTempo.stretch(original, 1));
        for (double factor : new double[]{.5, .8, 1.3, 2}) {
            var clip = Wav.decode(PcmTempo.stretch(original, factor));
            assertEquals(2 * factor, clip.seconds(), 1.0 / rate);
            int crossings = 0, first = rate / 10, last = clip.samples().length - rate / 10;
            for (int i = first + 1; i < last; i++) if (clip.samples()[i-1] <= 0 && clip.samples()[i] > 0) crossings++;
            assertEquals(200, crossings * (double) rate / (last - first), 4);
        }
    }
}
