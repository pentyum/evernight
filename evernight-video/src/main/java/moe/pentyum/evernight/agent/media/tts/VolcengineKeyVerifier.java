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

/** 用豆包 3.0 会话的 ready 确认音色权限，不发送待合成文本；自定义上游兼容音色列表接口鉴权与跳过验证直接保存。 */
public class VolcengineKeyVerifier {
    private static final URI ENDPOINT = URI.create("wss://" + VolcengineTtsProvider.HOST + "/api/v3/text-to-speech/");
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final VolcengineEndpoints endpoints;

    public record Result(String voiceId, String method, String keySource, int voiceCount, String modelId) {}

    public VolcengineKeyVerifier(VolcengineCredentials keys, VolcengineSpeakerCatalog catalog) {
        this(VolcengineEndpoints.single(null, keys, catalog));
    }

    public VolcengineKeyVerifier(VolcengineEndpoints endpoints) {
        this.endpoints = endpoints;
    }

    public String testKey(String input, boolean save) {
        return verify(VolcengineEndpoints.OFFICIAL_ID, input, save, false).voiceId();
    }

    public Result verify(String endpointId, String input, boolean save, boolean skipVerify) {
        var ep = endpoints.get(endpointId);
        if (ep.official()) {
            if (skipVerify) throw new TtsException(400, "官方默认上游地址必须通过连接鉴权后才能保存");
            String key = VolcengineCredentials.checked(!save && (input == null || input.isBlank()) ? ep.credentials().active() : input);
            String voiceId = ep.catalog().presets().values().stream().findFirst()
                    .orElseThrow(() -> new TtsException(400, "请先配置可用的豆包 3.0 音色")).id();
            verifyConnection(key, voiceId);
            if (save) {
                try {
                    ep.credentials().save(key);
                } catch (IOException e) {
                    throw new TtsException(500, "连接鉴权成功，但密钥文件写入失败，请检查视频服务的文件权限");
                }
            }
            return new Result(voiceId, "websocket", ep.credentials().source(), ep.catalog().presets().size(), ep.effectiveModelId());
        }
        return verifyCustom(ep, input, save, skipVerify);
    }

    private Result verifyCustom(VolcengineEndpoints.Endpoint ep, String input, boolean save, boolean skipVerify) {
        if (save && skipVerify) {
            try {
                ep.credentials().saveOptional(input);
            } catch (IOException e) {
                throw new TtsException(500, "密钥文件写入失败，请检查视频服务的文件权限");
            }
            try {
                ep.catalog().refresh();
            } catch (RuntimeException ignored) { /* 跳过验证保存时允许上游暂不可达，后续可手动同步音色 */ }
            return new Result("", "skipped", ep.credentials().source(), ep.catalog().presets().size(), ep.effectiveModelId());
        }
        String key;
        if (!save && (input == null || input.isBlank())) {
            if (!ep.credentials().configured()) throw new TtsException(400, "请输入上游 API Key");
            key = ep.credentials().active();
        } else if (input == null || input.isBlank()) {
            throw new TtsException(400, "请输入上游 API Key；若该本地服务无需鉴权，请点「跳过验证直接保存」");
        } else {
            key = VolcengineCredentials.checked(input);
        }

        VolcengineSpeakerCatalog.RemoteSnapshot remote = null;
        TtsException voicesError = null;
        try {
            remote = ep.catalog().fetchRemote(key);
        } catch (TtsException e) {
            if (e.getMessage() != null && (e.getMessage().contains("HTTP 401") || e.getMessage().contains("HTTP 403"))) {
                throw e;
            }
            voicesError = e;
        }
        String voiceId = remote != null && !remote.voices().isEmpty() ? remote.voices().values().iterator().next().id()
                : ep.catalog().presets().values().stream().findFirst().map(VolcengineVoices.Voice::id).orElse(null);
        String modelId = remote != null && remote.detectedModel() != null ? remote.detectedModel() : ep.effectiveModelId();

        String method = null;
        if (voiceId != null) {
            try {
                verifyConnection(ep.wsStreamingBaseUri(), key, voiceId, modelId);
                method = "websocket";
            } catch (TtsException wsError) {
                if (remote != null) {
                    method = "http-voices";
                } else {
                    throw new TtsException(wsError.status(), wsError.getMessage() + "（若上游仅提供 HTTP /streaming 接口，可点「跳过验证直接保存」）");
                }
            }
        } else if (remote != null) {
            method = "http-voices";
        } else {
            throw voicesError != null
                    ? new TtsException(voicesError.status(), voicesError.getMessage() + "（若上游暂未提供 /api/v3/tts/voices，可点「跳过验证直接保存」）")
                    : new TtsException(502, "未能完成上游鉴权验证，可检查 Base URL 或点「跳过验证直接保存」");
        }

        if (save) {
            try {
                ep.credentials().saveOptional(key);
            } catch (IOException e) {
                throw new TtsException(500, "连接鉴权成功，但密钥文件写入失败，请检查视频服务的文件权限");
            }
            if (remote != null) ep.catalog().applyRemote(remote);
        } else if (remote != null && remote.detectedModel() != null) {
            endpoints.updateModelId(ep.id(), remote.detectedModel());
        }
        int voiceCount = remote != null ? remote.voices().size() : ep.catalog().presets().size();
        return new Result(voiceId == null ? "" : voiceId, method, ep.credentials().source(), voiceCount,
                modelId != null ? modelId : ep.effectiveModelId());
    }

    void verifyConnection(String key, String voiceId) {
        verifyConnection(ENDPOINT, key, voiceId, VolcengineTtsProvider.MODEL);
    }

    void verifyConnection(URI wsBase, String key, String voiceId, String modelId) {
        var reply = new ConnectionReply();
        var builder = client.newWebSocketBuilder().connectTimeout(TIMEOUT)
                .header("X-Request-Id", UUID.randomUUID().toString());
        if (key != null && !key.isBlank()) builder.header("X-Api-Key", key);
        var opening = builder.buildAsync(VolcengineTtsProvider.voiceUri(wsBase, voiceId, "streaming-input"), reply);
        WebSocket socket = null;
        try {
            socket = await(opening);
            String init = modelId != null && !modelId.isBlank()
                    ? "{\"event\":\"init\",\"model_id\":\"" + modelId.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}"
                    : "{\"event\":\"init\"}";
            await(socket.sendText(init, true));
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
