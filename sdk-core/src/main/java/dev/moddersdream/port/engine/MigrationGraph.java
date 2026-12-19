package dev.moddersdream.port.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class MigrationGraph {
    private final Map<State, List<State>> edges = new LinkedHashMap<>();

    public MigrationGraph addHop(String from, String to) {
        return addHop(new State(MinecraftVersion.parse(from), MappingNamespace.MCP),
            new State(MinecraftVersion.parse(to), MappingNamespace.MCP));
    }

    public MigrationGraph addHop(State from, State to) {
        addDirectedHop(from, to);
        addDirectedHop(to, from);
        return this;
    }

    public MigrationGraph addDirectedHop(State from, State to) {
        edges.computeIfAbsent(Objects.requireNonNull(from, "from"), ignored -> new ArrayList<>())
            .add(Objects.requireNonNull(to, "to"));
        return this;
    }

    public List<Hop> findPath(String from, String to) {
        State source = new State(MinecraftVersion.parse(from), MappingNamespace.MCP);
        State target = new State(MinecraftVersion.parse(to), MappingNamespace.MCP);
        return findPath(source, target).stream()
            .map(hop -> new Hop(hop.from().version().toString(), hop.to().version().toString()))
            .toList();
    }

    public List<StateHop> findPath(State from, State to) {
        if (from.equals(to)) {
            if (!edges.containsKey(from)) {
                throw new IllegalArgumentException("Unknown migration state: " + from
                    + ". Add a version/namespace hop with the SDK mapping data.");
            }
            return List.of();
        }
        Map<State, State> parent = new LinkedHashMap<>();
        ArrayDeque<State> queue = new ArrayDeque<>();
        parent.put(from, null);
        queue.add(from);
        while (!queue.isEmpty()) {
            State current = queue.removeFirst();
            for (State next : edges.getOrDefault(current, List.of())) {
                if (parent.containsKey(next)) {
                    continue;
                }
                parent.put(next, current);
                if (next.equals(to)) {
                    return reconstruct(parent, from, to);
                }
                queue.addLast(next);
            }
        }
        throw new IllegalArgumentException("No migration route found from " + from + " to " + to
            + ". Add a version/namespace hop with the SDK mapping data.");
    }

    private static List<StateHop> reconstruct(Map<State, State> parent, State from, State to) {
        List<State> states = new ArrayList<>();
        for (State current = to; current != null; current = parent.get(current)) {
            states.add(current);
        }
        java.util.Collections.reverse(states);
        List<StateHop> path = new ArrayList<>();
        for (int i = 1; i < states.size(); i++) {
            path.add(new StateHop(states.get(i - 1), states.get(i)));
        }
        return List.copyOf(path);
    }

    public record State(MinecraftVersion version, MappingNamespace namespace) {
        public State {
            Objects.requireNonNull(version, "version");
            Objects.requireNonNull(namespace, "namespace");
            namespace = namespace.canonical();
        }

        public State(String version, MappingNamespace namespace) {
            this(MinecraftVersion.parse(version), namespace);
        }
    }

    public record Hop(String from, String to) { }

    public record StateHop(State from, State to) { }
}
