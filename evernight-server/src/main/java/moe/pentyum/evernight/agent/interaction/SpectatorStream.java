package moe.pentyum.evernight.agent.interaction;

import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Ordered SSE fan-out per match or run. Only server-authorized projections belong on this channel. */
public final class SpectatorStream<K> implements AutoCloseable {
    private record Message(String name, Object data, boolean last) {}
    private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
    private final Supplier<SseEmitter> factory;
    private final int buffer;
    private final long heartbeatMillis;
    private final Semaphore capacity;
    private volatile boolean closed;

    public SpectatorStream(Supplier<SseEmitter> factory, int buffer, int limit, long heartbeatMillis) {
        if (buffer < 1 || limit < 1 || heartbeatMillis < 0) throw new IllegalArgumentException("Invalid stream limits");
        this.factory = factory;
        this.buffer = buffer;
        this.capacity = new Semaphore(limit);
        this.heartbeatMillis = heartbeatMillis;
    }

    public SseEmitter connect(K key, BooleanSupplier authorized, String hello, Object greeting) {
        if (closed) throw new IllegalStateException("Stream closed");
        if (!capacity.tryAcquire()) throw new RejectedExecutionException("Stream capacity reached");
        Connection c;
        try { c = new Connection(key, authorized); }
        catch (RuntimeException e) { capacity.release(); throw e; }
        try {
            c.queue.add(new Message(hello, greeting, false));
            connections.add(c);
            c.emitter.onCompletion(c::stop);
            c.emitter.onTimeout(c::stop);
            c.emitter.onError(e -> c.stop());
            c.worker.start();
            if (closed) c.stop();
            return c.emitter;
        } catch (RuntimeException e) {
            c.stop();
            throw e;
        }
    }

    private final class Connection {
        final K key;
        final BooleanSupplier authorized;
        final SseEmitter emitter = factory.get();
        final ArrayBlockingQueue<Message> queue = new ArrayBlockingQueue<>(buffer);
        final AtomicBoolean stopped = new AtomicBoolean();
        final Thread worker = Thread.ofVirtual().unstarted(this::deliver);

        Connection(K key, BooleanSupplier authorized) { this.key = key; this.authorized = authorized; }

        void deliver() {
            try {
                while (!stopped.get() && authorized.getAsBoolean()) {
                    Message message = heartbeatMillis == 0 ? queue.take() : queue.poll(heartbeatMillis, TimeUnit.MILLISECONDS);
                    if (stopped.get() || !authorized.getAsBoolean()) break;
                    if (message == null) {
                        emitter.send(SseEmitter.event().comment("live"));
                    } else {
                        emitter.send(SseEmitter.event().name(message.name()).data(message.data()));
                        if (message.last()) break;
                    }
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (java.io.IOException | IllegalStateException disconnected) { /* Client disconnected. */ }
            finally {
                stop();
                try { emitter.complete(); } catch (IllegalStateException disconnected) { /* Already closed. */ }
            }
        }

        void stop() {
            if (stopped.compareAndSet(false, true)) {
                connections.remove(this);
                capacity.release();
                if (Thread.currentThread() != worker) worker.interrupt();
            }
        }
    }

    public void send(K key, String name, Object data, boolean last) {
        var message = new Message(name, data, last);
        for (Connection c : connections) if (c.key.equals(key) && !c.queue.offer(message)) c.stop();
    }

    public int size() { return connections.size(); }

    @Override public void close() {
        closed = true;
        connections.forEach(Connection::stop);
    }
}
