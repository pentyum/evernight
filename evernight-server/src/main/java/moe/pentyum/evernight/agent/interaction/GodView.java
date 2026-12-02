package moe.pentyum.evernight.agent.interaction;

import java.util.List;

/** State and ordered truth events from the same read transaction or game lock. */
public interface GodView<S,E> {
    S state();
    List<E> events();

    record Snapshot<S,E>(S state, List<E> events) implements GodView<S,E> {
        public Snapshot { events = List.copyOf(events); }
    }
}
