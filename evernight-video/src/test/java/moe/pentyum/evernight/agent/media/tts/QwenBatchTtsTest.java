package moe.pentyum.evernight.agent.media.tts;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class QwenBatchTtsTest {
    @TempDir Path dir;
    private final JsonMapper json = JsonMapper.builder().build();
    private HttpServer server;
    private String endpoint;
    private QwenTtsProvider qwen;
    private final Map<String, JsonNode> requests = new ConcurrentHashMap<>();
    private final AtomicInteger uploads = new AtomicInteger(), singleCalls = new AtomicInteger(),
            batchCalls = new AtomicInteger(), alignCalls = new AtomicInteger();
    private volatile boolean exposeBatch = true, exposeAlign = false;
    private static final byte[] PT_A = {'P', 'K', 3, 4, 1, 1, 1, 1};
    private static final byte[] PT_B = {'P', 'K', 3, 4, 2, 2, 2, 2};

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/config", ex -> {
            String deps = """
                    [{"id":7,"api_name":"save_prompt"},
                     {"id":9,"api_name":"load_prompt_and_gen"}"""
                    + (exposeBatch ? ",{\"id\":11,\"api_name\":\"load_prompt_and_gen_batch\"}" : "")
                    + (exposeAlign ? ",{\"id\":12,\"api_name\":\"align_timeline\"}" : "") + "]";
            String cfg = "{\"version\":\"6.17.3\",\"api_prefix\":\"/gradio_api\","
                    + "\"components\":[{\"id\":1,\"type\":\"markdown\",\"props\":{\"value\":\"# Qwen3 TTS Demo\"}}],"
                    + "\"dependencies\":" + deps + "}";
            send(ex, cfg.getBytes(StandardCharsets.UTF_8), "application/json");
        });
        server.createContext("/gradio_api/upload", ex -> {
            ex.getRequestBody().readAllBytes();
            int n = uploads.incrementAndGet();
            send(ex, ("[\"/tmp/up-" + n + "\"]").getBytes(StandardCharsets.UTF_8), "application/json");
        });
        server.createContext("/gradio_api/queue/join", ex -> {
            JsonNode req = json.readTree(ex.getRequestBody().readAllBytes());
            requests.put(req.path("session_hash").asString(), req);
            send(ex, "{\"event_id\":\"ev\"}".getBytes(StandardCharsets.UTF_8), "application/json");
        });
        server.createContext("/gradio_api/queue/data", ex -> {
            JsonNode req = requests.get(ex.getRequestURI().getQuery().substring("session_hash=".length()));
            int fn = req.path("fn_index").asInt();
            var data = json.createArrayNode();
            if (fn == 11) {
                batchCalls.incrementAndGet();
                JsonNode items = json.readTree(req.path("data").path(1).asString());
                var outFiles = json.createArrayNode();
                for (int i = 0; i < items.size(); i++) {
                    outFiles.add(json.createObjectNode().put("path", "/tmp/batch-" + i + ".wav"));
                }
                data.add(outFiles).add("Finished");
            } else if (fn == 12) {
                alignCalls.incrementAndGet();
                String text = req.path("data").path(1).asString();
                var words = json.createArrayNode();
                words.add(json.createObjectNode().put("word", text.substring(0, 1)).put("startTime", 0.0).put("endTime", 0.4));
                data.add(json.createObjectNode().set("words", words));
            } else {
                singleCalls.incrementAndGet();
                data.add(json.createObjectNode().put("path", "/tmp/single.wav")).add("Finished");
            }
            var msg = json.createObjectNode().put("msg", "process_completed").put("event_id", "ev").put("success", true);
            msg.set("output", json.createObjectNode().set("data", data));
            send(ex, ("data: " + json.writeValueAsString(msg) + "\n\n").getBytes(StandardCharsets.UTF_8), "text/event-stream");
        });
        server.createContext("/gradio_api/file=", ex -> {
            String path = ex.getRequestURI().getPath();
            int sec = path.contains("batch-1") ? 2 : 1;
            send(ex, PcmTempo.encode(new short[16000 * sec], 16000), "application/octet-stream");
        });
        server.start();
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        var props = new TtsConfig.Paths(endpoint, dir.toString(), dir.resolve("cache").toString(), "ffmpeg");
        var voices = new QwenVoices(props, json);
        qwen = new QwenTtsProvider(props, voices, json);
        qwen.importVoice("甲", PT_A);
        qwen.importVoice("乙", PT_B);
    }

    @AfterEach void stop() { if (server != null) server.stop(0); }

    @Test
    void batchesDeduplicatedPromptsPreservesOrderAndAppliesTempoAndAlignment() throws Exception {
        exposeBatch = true;
        exposeAlign = true;
        assertTrue(qwen.supportsBatch(endpoint));
        var reqs = List.of(
                new TtsProvider.Request(endpoint, "qwen3:甲", "第一句", 0.5, "1", "zh-CN"),
                new TtsProvider.Request(endpoint, "qwen3:乙", "Second", 1.0, "2", "en"),
                new TtsProvider.Request(endpoint, "qwen3:甲", "第三句", 1.0, "1", "zh-CN"));
        var out = qwen.synthesizeBatch(reqs);
        assertEquals(3, out.size());
        assertEquals(1, batchCalls.get());
        assertEquals(0, singleCalls.get());
        assertEquals(3, alignCalls.get());
        assertEquals(2 + 3, uploads.get()); // 2 unique .pt + 3 wavs for alignment
        assertEquals(0.5, Wav.decode(out.get(0)).seconds(), 0.02);
        assertEquals(2.0, Wav.decode(out.get(1)).seconds(), 0.02);
        assertEquals(1.0, Wav.decode(out.get(2)).seconds(), 0.02);
        for (byte[] wav : out) {
            assertTrue(new String(wav, StandardCharsets.ISO_8859_1).contains("ICMT"));
        }
    }

    @Test
    void fallsBackToSingleSynthesisWhenServerLacksBatchApi() throws Exception {
        exposeBatch = false;
        assertFalse(qwen.supportsBatch(endpoint));
        var reqs = List.of(
                new TtsProvider.Request(endpoint, "qwen3:甲", "一", 1.0, "1", "zh-CN"),
                new TtsProvider.Request(endpoint, "qwen3:乙", "二", 1.0, "2", "zh-CN"));
        var out = qwen.synthesizeBatch(reqs);
        assertEquals(2, out.size());
        assertEquals(0, batchCalls.get());
        assertEquals(2, singleCalls.get());
    }

    private static void send(HttpExchange ex, byte[] body, String type) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(200, body.length);
        try (var out = ex.getResponseBody()) { out.write(body); }
    }
}
