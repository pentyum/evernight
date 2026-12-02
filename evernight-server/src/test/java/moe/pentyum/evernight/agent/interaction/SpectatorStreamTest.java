package moe.pentyum.evernight.agent.interaction;

import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import static org.junit.jupiter.api.Assertions.*;

class SpectatorStreamTest {
    @Test void aSubscriberReceivesOnlyItsRunAndAuthorizationIsCheckedBeforeDelivery() throws Exception {
        var messages = new LinkedBlockingQueue<String>();
        var completed = new CountDownLatch(1);
        var permitted = new AtomicBoolean(true);
        try (var stream = new SpectatorStream<String>(() -> new SseEmitter() {
            @Override public void send(SseEventBuilder event) {
                for (var part : event.build()) if (List.of("hello-data","other-data","own-data","hidden-data").contains(part.getData()))
                    messages.add((String)part.getData());
            }
            @Override public void complete() { completed.countDown(); }
        }, 16, 1, 1000)) {
            stream.connect("A",permitted::get,"hello","hello-data");
            assertEquals("hello-data",messages.poll(3,TimeUnit.SECONDS));
            assertThrows(RejectedExecutionException.class,()->stream.connect("B",()->true,"hello","hello-data"));
            stream.send("B","step","other-data",false);
            stream.send("A","step","own-data",false);
            assertEquals("own-data",messages.poll(3,TimeUnit.SECONDS));
            permitted.set(false);
            stream.send("A","step","hidden-data",true);
            assertTrue(completed.await(3,TimeUnit.SECONDS));
            assertTrue(messages.isEmpty());
            assertEquals(0,stream.size());
        }
    }

    @Test void gemmaAndProviderQualifiedNamesResolveToTheModel() {
        assertEquals("gemma",AgentModels.identify("gateway/gemma-3").key());
        assertEquals("claude",AgentModels.identify("openai/claude-sonnet").key());
        assertNull(AgentModels.identify("unknown"));
    }
}
