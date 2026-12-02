package moe.pentyum.evernight.agent.media;

import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReplayEncoderTest {
    @Test void providerStoresTheBytesOfOneSuccessfulSynthesis() throws Exception {
        var calls=new ArrayList<String>();
        SpeechSynthesizer<String> synth=text->{calls.add(text);return new byte[]{1,2,3};};
        synth.synthesizeAndStore("观测",wav->{assertArrayEquals(new byte[]{1,2,3},wav);calls.add("saved");});
        assertEquals(java.util.List.of("观测","saved"),calls);
    }
}
