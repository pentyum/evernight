package moe.pentyum.evernight.agent.media;

import java.io.IOException;

/** A voice backend produces RIFF/WAVE bytes; a provider with disposable sessions may release them after save. */
@FunctionalInterface
public interface SpeechSynthesizer<R> {
    byte[] synthesize(R request) throws IOException, InterruptedException;

    @FunctionalInterface interface AudioStore { void save(byte[] wav) throws IOException; }

    default void synthesizeAndStore(R request, AudioStore target) throws IOException, InterruptedException {
        target.save(synthesize(request));
    }
}
