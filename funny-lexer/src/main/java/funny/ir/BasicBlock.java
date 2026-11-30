package funny.ir;

import funny.ir.Ir.Instruction;
import java.util.List;

public record BasicBlock(int index, List<String> labels, List<Instruction> instructions, List<Integer> successors) {
    public BasicBlock {
        labels = List.copyOf(labels);
        instructions = List.copyOf(instructions);
        successors = List.copyOf(successors);
    }
    public String label() { return labels.isEmpty() ? "B" + index : labels.getFirst(); }
}
