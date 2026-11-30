package funny.ir;

import funny.ir.Ir.Instruction;
import funny.ir.Ir.Operand;
import funny.ir.Ir.Temporary;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Liveness {
    private Liveness() {}

    public record Result(Map<Integer, Set<Operand>> liveIn, Map<Integer, Set<Operand>> liveOut) {}

    public static Result analyze(ControlFlowGraph cfg) {
        var use = new LinkedHashMap<Integer, Set<Operand>>();
        var def = new LinkedHashMap<Integer, Set<Operand>>();
        var liveIn = new LinkedHashMap<Integer, Set<Operand>>();
        var liveOut = new LinkedHashMap<Integer, Set<Operand>>();

        for (BasicBlock block : cfg.blocks()) {
            var blockUse = new LinkedHashSet<Operand>();
            var blockDef = new LinkedHashSet<Operand>();
            for (Instruction instruction : block.instructions()) {
                for (Operand operand : instruction.uses()) if (!blockDef.contains(operand)) blockUse.add(operand);
                blockDef.addAll(instruction.defs());
            }
            use.put(block.index(), blockUse);
            def.put(block.index(), blockDef);
            liveIn.put(block.index(), new LinkedHashSet<>());
            liveOut.put(block.index(), new LinkedHashSet<>());
        }

        boolean changed;
        do {
            changed = false;
            List<BasicBlock> blocks = cfg.blocks();

            for (int i = blocks.size() - 1; i >= 0; i--) {
                BasicBlock block = blocks.get(i);
                var newOut = new LinkedHashSet<Operand>();
                for (int successor : block.successors()) newOut.addAll(liveIn.get(successor));
                var newIn = new LinkedHashSet<>(newOut);
                newIn.removeAll(def.get(block.index()));
                newIn.addAll(use.get(block.index()));
                if (!newOut.equals(liveOut.get(block.index())) || !newIn.equals(liveIn.get(block.index()))) {
                    liveOut.put(block.index(), newOut);
                    liveIn.put(block.index(), newIn);
                    changed = true;
                }
            }
        } while (changed);
        return new Result(immutableSets(liveIn), immutableSets(liveOut));
    }

    private static Map<Integer, Set<Operand>> immutableSets(Map<Integer, Set<Operand>> source) {
        var result = new LinkedHashMap<Integer, Set<Operand>>();

        source.forEach((key, value) -> result.put(key, Set.copyOf(value)));

        return Map.copyOf(result);
    }

    public static InterferenceGraph interference(ControlFlowGraph cfg) {
        Result liveness = analyze(cfg);
        var graph = new InterferenceGraph();

        for (BasicBlock block : cfg.blocks()) {
            for (Instruction instruction : block.instructions()) {
                instruction.defs().stream().filter(Temporary.class::isInstance).map(Temporary.class::cast).forEach(graph::addNode);
                instruction.uses().stream().filter(Temporary.class::isInstance).map(Temporary.class::cast).forEach(graph::addNode);
            }
            var live = new LinkedHashSet<>(liveness.liveOut().get(block.index()));
            List<Instruction> instructions = block.instructions();

            for (int i = instructions.size() - 1; i >= 0; i--) {
                Instruction instruction = instructions.get(i);
                List<Temporary> defs = instruction.defs().stream().filter(Temporary.class::isInstance)
                        .map(Temporary.class::cast).toList();
                List<Temporary> liveTemps = live.stream().filter(Temporary.class::isInstance)
                        .map(Temporary.class::cast).toList();

                for (Temporary destination : defs) {
                    for (Temporary other : liveTemps) graph.addEdge(destination, other);
                }

                for (int left = 0; left < defs.size(); left++)
                    for (int right = left + 1; right < defs.size(); right++) graph.addEdge(defs.get(left), defs.get(right));

                live.removeAll(instruction.defs());
                live.addAll(instruction.uses());
            }
        }
        return graph;
    }
}
