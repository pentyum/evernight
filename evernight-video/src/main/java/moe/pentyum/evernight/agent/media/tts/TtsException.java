package moe.pentyum.evernight.agent.media.tts;

public final class TtsException extends RuntimeException {
    private final int status;
    public TtsException(int status, String message) { super(message); this.status = status; }
    public int status() { return status; }
    public static String message(Throwable e) {
        Throwable c = e;
        while (c.getCause() != null && (c.getMessage() == null || c.getMessage().isBlank())) {
            c = c.getCause();
        }
        String m = c.getMessage();
        if (c instanceof java.net.ConnectException || c instanceof java.net.http.HttpConnectTimeoutException) {
            return "连接失败（" + c.getClass().getSimpleName() + "）";
        }
        return m == null || m.isBlank() ? c.getClass().getSimpleName() : m;
    }
}
