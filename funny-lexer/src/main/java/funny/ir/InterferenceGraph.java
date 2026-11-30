package funny.ir;

import funny.ir.Ir.Temporary;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class InterferenceGraph {
    private final Map<Temporary, Set<Temporary>> edges = new LinkedHashMap<>();

    public void addNode(Temporary node) { edges.computeIfAbsent(node, ignored -> new LinkedHashSet<>()); }

    public void addEdge(Temporary left, Temporary right) {
        addNode(left); addNode(right);
        if (!left.equals(right)) { edges.get(left).add(right); edges.get(right).add(left); }
    }

    public Map<Temporary, Set<Temporary>> edges() {
        var copy = new LinkedHashMap<Temporary, Set<Temporary>>();

        edges.forEach((node, neighbours) -> copy.put(node, Set.copyOf(neighbours)));

        return Map.copyOf(copy);
    }

    public int nodeCount() { return edges.size(); }
    public int edgeCount() { return edges.values().stream().mapToInt(Set::size).sum() / 2; }

    public Map<Temporary, Integer> greedyColor() {
        List<Temporary> order = new ArrayList<>(edges.keySet());
        order.sort(Comparator.<Temporary>comparingInt(t -> edges.get(t).size()).reversed()
                .thenComparingInt(Temporary::id));

        var colors = new LinkedHashMap<Temporary, Integer>();
        for (Temporary node : order) {
            var unavailable = new LinkedHashSet<Integer>();

            for (Temporary neighbour : edges.get(node)) {
                Integer color = colors.get(neighbour);
                if (color != null) unavailable.add(color);
            }
            int color = 0;
            while (unavailable.contains(color)) color++;

            colors.put(node, color);
        }

        return Map.copyOf(colors);
    }
    public int colorCount() { return greedyColor().values().stream().mapToInt(Integer::intValue).max().orElse(-1) + 1; }

    public String toDot(String name) {
        var out = new StringBuilder("graph \"").append(escape(name)).append("\" {\n");
        edges.keySet().stream().sorted(Comparator.comparingInt(Temporary::id))
                .forEach(node -> out.append("  t").append(node.id()).append(";\n"));
        edges.forEach((node, neighbours) -> neighbours.stream().filter(other -> node.id() < other.id())
                .forEach(other -> out.append("  t").append(node.id()).append(" -- t").append(other.id()).append(";\n")));
        return out.append("}\n").toString();
    }
    private static String escape(String text) { return text.replace("\\", "\\\\").replace("\"", "\\\""); }
}
