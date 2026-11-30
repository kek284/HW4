package funny.ir;

import funny.ir.Ir.*;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class ControlFlowGraph {
    private static final class MutableBlock {
        private final int index;
        private final List<String> labels = new ArrayList<>();
        private final List<Instruction> instructions = new ArrayList<>();
        private MutableBlock(int index) { this.index = index; }
        private String displayLabel() { return labels.isEmpty() ? "B" + index : labels.getFirst(); }
    }

    private final IrFunction function;
    private final List<BasicBlock> blocks;
    private final Map<String, Integer> labelToBlock;

    private ControlFlowGraph(IrFunction function, List<BasicBlock> blocks, Map<String, Integer> labelToBlock) {
        this.function = function;
        this.blocks = List.copyOf(blocks);
        this.labelToBlock = Map.copyOf(labelToBlock);
    }

    public static ControlFlowGraph build(IrFunction function) {
        var mutable = new ArrayList<MutableBlock>();
        MutableBlock current = null;

        for (Instruction instruction : function.instructions()) {
            if (instruction instanceof Label label) {
                if (current == null) {
                    current = new MutableBlock(mutable.size());
                    mutable.add(current);
                } else if (!current.instructions.isEmpty()) {
                    current = new MutableBlock(mutable.size());
                    mutable.add(current);
                }
                current.labels.add(label.name());
            } else {
                if (current == null) {
                    current = new MutableBlock(mutable.size());
                    mutable.add(current);
                }
                current.instructions.add(instruction);
                if (instruction.isTerminator()) current = null;
            }
        }

        if (mutable.isEmpty()) mutable.add(new MutableBlock(0));

        var labels = new LinkedHashMap<String, Integer>();

        for (MutableBlock block : mutable)
            for (String label : block.labels)
                if (labels.putIfAbsent(label, block.index) != null)
                    throw new IllegalArgumentException("Duplicate IR label: " + label);

        var blocks = new ArrayList<BasicBlock>();

        for (MutableBlock block : mutable) {
            var successors = new LinkedHashSet<Integer>();
            Instruction last = block.instructions.isEmpty() ? null : block.instructions.getLast();
            
            if (last instanceof Jump jump) addTarget(successors, labels, jump.target());
            else if (last instanceof Branch branch) {
                addTarget(successors, labels, branch.whenTrue());
                addTarget(successors, labels, branch.whenFalse());
            } else if (!(last instanceof Return) && block.index + 1 < mutable.size()) {
                successors.add(block.index + 1);
            }
            blocks.add(new BasicBlock(block.index, block.labels, block.instructions, List.copyOf(successors)));
        }
        return new ControlFlowGraph(function, blocks, labels);
    }

    private static void addTarget(Set<Integer> successors, Map<String, Integer> labels, String target) {
        Integer index = labels.get(target);
        if (index == null) throw new IllegalArgumentException("Undefined IR label: " + target);
        successors.add(index);
    }

    public IrFunction function() { return function; }
    public List<BasicBlock> blocks() { return blocks; }
    public Map<String, Integer> labelToBlock() { return labelToBlock; }

    public IrFunction reachableFunction() {
        if (blocks.isEmpty()) return function;

        var reachable = new LinkedHashSet<Integer>();
        var pending = new ArrayDeque<Integer>();
        pending.add(0);
        while (!pending.isEmpty()) {
            int index = pending.removeFirst();
            if (!reachable.add(index)) continue;
            for (int successor : blocks.get(index).successors()) pending.addLast(successor);
        }

        var instructions = new ArrayList<Instruction>();

        for (BasicBlock block : blocks) {
            if (!reachable.contains(block.index())) continue;
            for (String label : block.labels()) instructions.add(new Label(label));
            instructions.addAll(block.instructions());
        }
        return function.withInstructions(instructions);
    }

    public List<Instruction> toInstructions() {
        var result = new ArrayList<Instruction>();

        for (BasicBlock block : blocks) {
            if (block.labels().isEmpty()) result.add(new Label(block.label()));
            else for (String label : block.labels()) result.add(new Label(label));
            result.addAll(block.instructions());
        }
        return List.copyOf(result);
    }

    public String toDot() {
        var out = new StringBuilder("digraph \"CFG_").append(escape(function.name())).append("\" {\n  node [shape=box];\n");

        for (BasicBlock block : blocks) {
            String title = block.label() + "\\l" + String.join("\\l", block.instructions().stream().map(Object::toString).toList()) + "\\l";
            out.append("  b").append(block.index()).append(" [label=\"").append(escape(title)).append("\"];\n");
        }

        for (BasicBlock block : blocks)
            for (int successor : block.successors())
                out.append("  b").append(block.index()).append(" -> b").append(successor).append(";\n");
        return out.append("}\n").toString();
    }

    private static String escape(String text) { return text.replace("\"", "\\\""); }
}
