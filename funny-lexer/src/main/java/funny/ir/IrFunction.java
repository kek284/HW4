package funny.ir;

import funny.ir.Ir.Instruction;
import java.util.List;

public record IrFunction(String name, List<String> parameters, List<String> returns,
                         List<String> locals, int temporaryCount, List<Instruction> instructions) {
    public IrFunction {
        parameters = List.copyOf(parameters);
        returns = List.copyOf(returns);
        locals = List.copyOf(locals);
        instructions = List.copyOf(instructions);
    }
    public IrFunction withInstructions(List<Instruction> replacement) {
        int max = replacement.stream().flatMap(i -> java.util.stream.Stream.concat(i.defs().stream(), i.uses().stream()))
                .filter(Ir.Temporary.class::isInstance).map(Ir.Temporary.class::cast)
                .mapToInt(Ir.Temporary::id).max().orElse(-1);
        return new IrFunction(name, parameters, returns, locals, max + 1, replacement);
    }
}
