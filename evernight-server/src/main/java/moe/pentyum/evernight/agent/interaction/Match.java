package moe.pentyum.evernight.agent.interaction;

import java.util.function.Supplier;

/** A game room may outlive the individual Agent runs it contains. */
public interface Match {
    String id();
    boolean closed();

    default void requireOpen(Supplier<? extends RuntimeException> onClosed) {
        if (closed()) throw onClosed.get();
    }
}
