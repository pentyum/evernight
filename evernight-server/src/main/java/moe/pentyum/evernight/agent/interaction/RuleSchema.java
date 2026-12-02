package moe.pentyum.evernight.agent.interaction;

import java.util.*;

/** Ordered game settings. A match resolves its defaults once and retains its own immutable values. */
public final class RuleSchema<T> {
    public record Field<T>(String key, T defaultValue, List<T> choices, String dependsOn, String alias) {
        public Field {
            Objects.requireNonNull(key);
            Objects.requireNonNull(defaultValue);
            choices = List.copyOf(choices);
            if (!choices.contains(defaultValue)) throw new IllegalArgumentException("Invalid default for " + key);
        }

        public static Field<Boolean> flag(String key, boolean value) { return flag(key,value,null,null); }

        public static Field<Boolean> flag(String key, boolean value, String parent, String alias) {
            return new Field<>(key,value,List.of(false,true),parent,alias);
        }

        public static <V> Field<V> choice(String key, V value, List<V> choices) {
            return new Field<>(key,value,choices,null,null);
        }

        private T resolve(Map<String,?> input) {
            Object supplied=input.get(key);
            if (supplied==null && alias!=null) supplied=input.get(alias);
            if (supplied==null) return defaultValue;
            for (T choice:choices) if (choice.equals(supplied)) return choice;
            throw new IllegalArgumentException("Invalid value for " + key + ": " + supplied);
        }
    }

    private final Map<String,Field<? extends T>> fields;

    public RuleSchema(List<? extends Field<? extends T>> definitions) {
        var byKey=new LinkedHashMap<String,Field<? extends T>>();
        for (var field:definitions) {
            if (byKey.putIfAbsent(field.key(),field)!=null) throw new IllegalArgumentException("Duplicate rule: " + field.key());
        }
        for (var field:definitions) {
            var seen=new HashSet<String>();
            for (var parent=field.dependsOn();parent!=null;parent=byKey.get(parent).dependsOn()) {
                if (!seen.add(parent)) throw new IllegalArgumentException("Cyclic rule dependency: " + parent);
                if (!byKey.containsKey(parent) || !(byKey.get(parent).defaultValue() instanceof Boolean))
                    throw new IllegalArgumentException("Expected a flag as parent: " + parent);
            }
        }
        fields=Collections.unmodifiableMap(byKey);
    }

    public Collection<Field<? extends T>> fields() { return fields.values(); }

    public Snapshot<T> snapshot(Map<String,?> input) {
        var values=new LinkedHashMap<String,T>();
        for (var f:fields.values()) values.put(f.key(),f.resolve(input));
        return new Snapshot<>(this,values);
    }

    public static final class Snapshot<T> {
        private final RuleSchema<T> schema;
        private final Map<String,T> values;
        private Snapshot(RuleSchema<T> schema, Map<String,T> values) {
            this.schema=schema;
            this.values=Collections.unmodifiableMap(values);
        }
        public Map<String,T> values() { return values; }
        public boolean applicable(String key) {
            var field=schema.fields.get(key);
            if (field==null) throw new IllegalArgumentException("Unknown rule: " + key);
            for (String p=field.dependsOn();p!=null;p=schema.fields.get(p).dependsOn())
                if (!Boolean.TRUE.equals(values.get(p))) return false;
            return true;
        }
        public boolean enabled(String key) { return applicable(key) && Boolean.TRUE.equals(values.get(key)); }
        public Snapshot<T> with(String key,T value) {
            var field=schema.fields.get(key);
            if (field==null || !field.choices().contains(value)) throw new IllegalArgumentException("Invalid rule update: " + key);
            var changed=new LinkedHashMap<>(values);
            changed.put(key,value);
            return new Snapshot<>(schema,changed);
        }
    }
}
