package moe.pentyum.evernight.agent.media.tts;


import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.ByteBuffer;
import tools.jackson.databind.json.JsonMapper;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 用豆包 3.0 会话的 ready 确认音色权限，不发送待合成文本。 */
public class VolcengineKeyVerifier {
    private static final URI ENDPOINT = URI.create("wss://" + VolcengineTtsProvider.HOST + "/api/v3/text-to-speech/");
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final VolcengineCredentials keys;
    private final VolcengineSpeakerCatalog catalog;

    public VolcengineKeyVerifier(VolcengineCredentials keys, VolcengineSpeakerCatalog catalog) {
        this.keys = keys;
        this.catalog = catalog;
    }

    public String testKey(String input, boolean save) {
        String key = VolcengineCredentials.checked(!save && (input == null || input.isBlank()) ? keys.active() : input);
        String voiceId = catalog.presets().values().stream().findFirst().orElseThrow(() -> new TtsException(400, "请先配置可用的豆包 3.0 音色")).id();
        verifyConnection(key, voiceId);
        if (save) {
            try {
                keys.save(key);
            } catch (IOException e) {
                throw new TtsException(500, "连接鉴权成功，但密钥文件写入失败，请检查视频服务的文件权限");
            }
        }
        return voiceId;
    }

    void verifyConnection(String key, String voiceId) {
        var reply = new ConnectionReply();
        var opening = client.newWebSocketBuilder().connectTimeout(TIMEOUT)
                .header("X-Api-Key", key).header("X-Request-Id", UUID.randomUUID().toString())
                .buildAsync(VolcengineTtsProvider.voiceUri(ENDPOINT, voiceId, "streaming-input"), reply);
        WebSocket socket = null;
        try {
            socket = await(opening);
            await(socket.sendText("{\"event\":\"init\",\"model_id\":\"" + VolcengineTtsProvider.MODEL + "\"}", true));
            await(reply.started);
            try {
                await(socket.sendClose(WebSocket.NORMAL_CLOSURE, ""));
            } catch (ExecutionException | TimeoutException ignored) { /* release the acknowledged session below */ }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TtsException(503, "密钥验证已中断");
        } catch (TimeoutException e) {
            throw new TtsException(504, "火山引擎连接鉴权超时");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof WebSocketHandshakeException handshake) {
                int status = handshake.getResponse().statusCode();
                String hint = status == 403 ? "，请检查密钥所属项目是否已开通豆包语音合成 3.0 并获准使用该音色" : "";
                throw new TtsException(502, "火山引擎拒绝连接（HTTP " + status + "）" + hint);
            }
            throw new TtsException(502, "火山引擎连接鉴权未完成，请检查网络或资源权限");
        } finally {
            if (socket == null) opening.cancel(true);
            else socket.abort();
        }
    }

    private static <T> T await(CompletableFuture<T> future) throws InterruptedException, ExecutionException, TimeoutException {
        return future.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    }

    static final class ConnectionReply implements WebSocket.Listener {
        private static final JsonMapper JSON = JsonMapper.builder().build();
        final CompletableFuture<Void> started = new CompletableFuture<>();
        private final StringBuilder message = new StringBuilder();

        @Override public void onOpen(WebSocket socket) { socket.request(1); }

        @Override public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            if (message.length() + data.length() > 65_536) { fail(); return null; }
            message.append(data);
            if (last) {
                try {
                    if ("ready".equals(JSON.readTree(message.toString()).path("event").asString(""))) started.complete(null);
                    else fail();
                } catch (RuntimeException invalid) { fail(); }
                message.setLength(0);
            }
            socket.request(1);
            return null;
        }

        @Override public CompletionStage<?> onBinary(WebSocket socket, ByteBuffer data, boolean last) { fail(); return null; }
        @Override public CompletionStage<?> onClose(WebSocket socket, int status, String reason) { fail(); return null; }
        @Override public void onError(WebSocket socket, Throwable error) { fail(); }

        private void fail() { started.completeExceptionally(new IOException("未收到豆包 3.0 会话就绪事件")); }
    }
}
