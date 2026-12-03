package moe.pentyum.evernight.agent.media.tts;

public interface TtsConfig {
    record Paths(String ttsUrl, String outputDir, String cacheDir, String ffmpeg) implements TtsConfig {}
    String ttsUrl();
    String outputDir();
    String cacheDir();
    String ffmpeg();
    default String calmVoiceTag(String voice) { return ""; }
}
