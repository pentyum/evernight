package moe.pentyum.evernight.agent.media.tts;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** Gradio 配置、文件传输和队列协议；每个实例有独立的会话。 */
final class GradioClient {
    static final long IDLE_MS = 3 * 60_000L;
    static final long MAX_CALL_MS = 45 * 60_000L;
    private final String base;
    private final HttpClient http;
    private final JsonMapper json;
    private final String session = UUID.randomUUID().toString().replace("-", "");
    private JsonNode config;
    private String api;
    long idleMs = IDLE_MS;

    GradioClient(String endpoint, HttpClient http, JsonMapper json) {
        this.base = normalize(endpoint);
        this.http = http;
        this.json = json;
    }

    static String normalize(String endpoint) {
        String value = endpoint == null ? "" : endpoint.strip().replaceAll("/+$", "");
        return value.isEmpty() || value.matches("(?i)^https?://.*") ? value : "http://" + value;
    }

    String base() { return base; }

    JsonNode config() throws IOException, InterruptedException {
        if (config == null) {
            if (base.isEmpty()) throw new IOException("未填写配音服务器地址");
            var response = http.send(HttpRequest.newBuilder(URI.create(base + "/config"))
                    .timeout(Duration.ofSeconds(8)).build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) throw new IOException("读取 Gradio 配置失败 HTTP " + response.statusCode());
            JsonNode cfg = json.readTree(response.body());
            if (cfg.isString()) cfg = json.readTree(cfg.asString()); // 部分挂载到 FastAPI 的 WebUI 返回 JSON 字符串。
            if (!cfg.path("components").isArray() || !cfg.path("dependencies").isArray())
                throw new IOException("返回内容不是 Gradio 配置");
            api = cfg.path("api_prefix").asString("/gradio_api");
            config = cfg;
        }
        return config;
    }

    static JsonNode dependency(JsonNode cfg, String name) throws IOException {
        for (JsonNode d : cfg.path("dependencies")) {
            if (name.equals(d.path("api_name").asString(""))) return d;
        }
        throw new IOException("WebUI 缺少接口 " + name);
    }

    boolean has(String name) throws IOException, InterruptedException {
        for (JsonNode d : config().path("dependencies")) {
            if (name.equals(d.path("api_name").asString(""))) return true;
        }
        return false;
    }

    /** 上传至远端自己的 Gradio 缓存，不能把视频服务器上的路径直接传给远端。 */
    JsonNode upload(byte[] data, String name) throws IOException, InterruptedException {
        config();
        String boundary = "speech-" + UUID.randomUUID();
        byte[] head = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"files\"; filename=\""
                + name + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        var response = http.send(HttpRequest.newBuilder(URI.create(base + api + "/upload"))
                        .timeout(Duration.ofMinutes(2)).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                        .POST(HttpRequest.BodyPublishers.concat(HttpRequest.BodyPublishers.ofByteArray(head),
                                HttpRequest.BodyPublishers.ofByteArray(data), HttpRequest.BodyPublishers.ofByteArray(tail))).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) throw new IOException("上传到配音服务器失败 HTTP " + response.statusCode());
        String path = json.readTree(response.body()).path(0).asString("");
        if (path.isBlank()) throw new IOException("配音服务器未返回上传文件路径");
        return json.createObjectNode().put("path", path).put("orig_name", name)
                .set("meta", json.createObjectNode().put("_type", "gradio.FileData"));
    }

    byte[] download(String path) throws IOException, InterruptedException {
        config();
        String encoded = URLEncoder.encode(path, StandardCharsets.UTF_8).replace("+", "%20");
        var response = http.send(HttpRequest.newBuilder(URI.create(base + api + "/file=" + encoded))
                .timeout(Duration.ofMinutes(2)).build(), HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException("下载配音服务器文件失败 HTTP " + response.statusCode());
        return response.body();
    }

    /** 普通文件直接下载；流式 Audio 组件的 HLS 在队列完成后转成完整 WAV，保留所有分句。 */
    byte[] downloadAudio(JsonNode file, String ffmpeg) throws IOException, InterruptedException {
        String path = file.isString() ? file.asString() : file.path("path").asString("");
        if (path.isBlank()) throw new IOException("配音服务器没有返回合成音频");
        if (!file.path("is_stream").asBoolean(false) && !path.endsWith(".m3u8")) return download(path);
        config();
        String encoded = URLEncoder.encode(path, StandardCharsets.UTF_8).replace("+", "%20").replace("%2F", "/");
        String url = base + api + "/stream/" + encoded;
        Path dir = Files.createTempDirectory("evernight-gradio-audio-");
        Path wav = dir.resolve("audio.wav"), report = dir.resolve("ffmpeg.log");
        Process process = null;
        try {
            try {
                process = new ProcessBuilder(ffmpeg == null || ffmpeg.isBlank() ? "ffmpeg" : ffmpeg,
                        "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-rw_timeout", "15000000",
                        "-i", url, "-map", "0:a:0", "-ac", "1", "-c:a", "pcm_s16le", wav.toString())
                        .redirectErrorStream(true).redirectOutput(report.toFile()).start();
            } catch (IOException e) {
                throw new IOException("Gradio 流式音频需要视频服务器安装 ffmpeg，或配置 ffmpeg", e);
            }
            if (!process.waitFor(120, TimeUnit.SECONDS)) throw new IOException("Gradio 流式音频转 WAV 超时");
            if (process.exitValue() != 0) {
                String details = Files.readString(report).strip();
                throw new IOException("Gradio 流式音频转 WAV 失败：" + details.substring(Math.max(0, details.length() - 300)));
            }
            return Files.readAllBytes(wav);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                process.onExit().join();
            }
            Files.deleteIfExists(wav);
            Files.deleteIfExists(report);
            Files.deleteIfExists(dir);
        }
    }

    /** Queue/SSE 支持生成进度与心跳，并对挂起的连接施加空闲和总时长限制。 */
    JsonNode run(String name, ArrayNode data) throws IOException, InterruptedException {
        JsonNode cfg = config();
        JsonNode dependency = dependency(cfg, name);
        int index = dependency.path("id").asInt(-1);
        if (index < 0) {
            int i = 0;
            for (JsonNode d : cfg.path("dependencies")) {
                if (d == dependency) { index = i; break; }
                i++;
            }
        }
        var body = json.createObjectNode().put("fn_index", index).put("session_hash", session);
        body.set("data", data);
        body.putNull("event_data");
        body.putNull("trigger_id");
        var joined = http.send(HttpRequest.newBuilder(URI.create(base + api + "/queue/join"))
                        .timeout(Duration.ofSeconds(20)).header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (joined.statusCode() != 200) throw new IOException(name + " 排队失败 HTTP " + joined.statusCode());
        String event = json.readTree(joined.body()).path("event_id").asString("");
        if (event.isBlank()) throw new IOException(name + " 没有返回任务编号");
        var response = http.send(HttpRequest.newBuilder(URI.create(base + api + "/queue/data?session_hash=" + session))
                .timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofInputStream());
        InputStream feed = response.body();
        if (response.statusCode() != 200) {
            feed.close();
            throw new IOException(name + " 推流失败 HTTP " + response.statusCode());
        }
        AtomicLong lastLine = new AtomicLong(System.currentTimeMillis());
        long deadline = System.currentTimeMillis() + MAX_CALL_MS;
        AtomicBoolean done = new AtomicBoolean();
        AtomicReference<String> timeout = new AtomicReference<>();
        Thread guard = Thread.ofVirtual().start(() -> {
            while (!done.get()) {
                try { Thread.sleep(Math.min(2000, Math.max(100, idleMs / 4))); }
                catch (InterruptedException e) { return; }
                long now = System.currentTimeMillis();
                String reason = now - lastLine.get() > idleMs ? "超过 " + Math.max(1, idleMs / 1000) + " 秒没有任何响应"
                        : now > deadline ? "超过 45 分钟仍未完成" : null;
                if (reason != null && !done.get()) {
                    timeout.set(reason);
                    try { feed.close(); } catch (IOException ignored) { }
                    return;
                }
            }
        });
        try (var reader = new BufferedReader(new InputStreamReader(feed, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lastLine.set(System.currentTimeMillis());
                if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (!line.startsWith("data:")) continue;
                JsonNode message = json.readTree(line.substring(5).strip());
                if (message.has("event_id") && !event.equals(message.path("event_id").asString(""))) continue;
                String kind = message.path("msg").asString("");
                if ("process_completed".equals(kind)) {
                    if (!message.path("success").asBoolean(false))
                        throw new IOException(name + " 失败：" + message.path("output").path("error").asString("未知错误"));
                    return message.path("output").path("data");
                }
                if ("unexpected_error".equals(kind) || "close_stream".equals(kind))
                    throw new IOException(name + " 失败：" + message.path("message").asString(kind));
            }
        } catch (IOException e) {
            if (timeout.get() != null) throw new IOException("配音服务器" + timeout.get() + "，已断开（" + name + "）", e);
            throw e;
        } finally {
            done.set(true);
            guard.interrupt();
        }
        throw new IOException(timeout.get() == null ? name + " 连接中断" : "配音服务器" + timeout.get());
    }
}
