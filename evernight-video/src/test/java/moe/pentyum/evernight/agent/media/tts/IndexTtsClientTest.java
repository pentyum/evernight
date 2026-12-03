package moe.pentyum.evernight.agent.media.tts;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.*;

/** 用一个假的 Gradio 服务验证：结果推流挂住（不推消息也不断开）时，客户端会按空闲超时主动断开，而不是永远等下去。 */
class IndexTtsClientTest {

    private HttpServer server;
    private final CountDownLatch release = new CountDownLatch(1);

    private static final String CONFIG = """
            {"version":"5.45.0","api_prefix":"/gradio_api","components":[{"id":1,"type":"html","props":{"value":"<h2>假 TTS</h2>"}}],
             "dependencies":[{"id":0,"api_name":"refresh_preset_choices","inputs":[],"outputs":[]},
                             {"id":1,"api_name":"on_preset_load","inputs":[],"outputs":[]},
                             {"id":2,"api_name":"gen_single","inputs":[],"outputs":[]}]}
            """;

    private int start(boolean hang) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/config", ex -> reply(ex, CONFIG));
        server.createContext("/gradio_api/queue/join", ex -> reply(ex, "{\"event_id\":\"e1\"}"));
        server.createContext("/gradio_api/queue/data", ex -> {
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            OutputStream out = ex.getResponseBody();
            out.write("data: {\"msg\":\"estimation\",\"event_id\":\"e1\"}\n\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            if (!hang) {
                out.write(("data: {\"msg\":\"process_completed\",\"event_id\":\"e1\",\"success\":true,"
                        + "\"output\":{\"data\":[{\"choices\":[[\"\",\"\"],[\"钟离\",\"钟离\"]]}]}}\n\n").getBytes(StandardCharsets.UTF_8));
                out.close();
                return;
            }
            try {
                release.await();   // 挂住：连接保持打开但不再推送任何消息
            } catch (InterruptedException ignored) {
                // 结束
            }
            out.close();
        });
        server.start();
        return server.getAddress().getPort();
    }

    private static void reply(com.sun.net.httpserver.HttpExchange ex, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(200, b.length);
        try (OutputStream o = ex.getResponseBody()) {
            o.write(b);
        }
    }

    @AfterEach
    void stop() {
        release.countDown();
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void hungStreamTimesOutInsteadOfWaitingForever() throws Exception {
        int port = start(true);
        IndexTtsClient c = new IndexTtsClient("http://127.0.0.1:" + port, HttpClient.newHttpClient(), JsonMapper.builder().build());
        c.idleMs = 1000;
        long t0 = System.currentTimeMillis();
        IOException e = assertThrows(IOException.class, c::presets);
        long spent = System.currentTimeMillis() - t0;
        assertTrue(e.getMessage().contains("没有任何响应"), e.getMessage());
        assertTrue(spent < 10_000, "应在空闲超时后很快断开，实际 " + spent + "ms");
    }

    @Test
    void normalStreamStillWorks() throws Exception {
        int port = start(false);
        IndexTtsClient c = new IndexTtsClient("http://127.0.0.1:" + port, HttpClient.newHttpClient(), JsonMapper.builder().build());
        c.idleMs = 1000;
        assertEquals(java.util.List.of("钟离"), c.presets());
    }
}
