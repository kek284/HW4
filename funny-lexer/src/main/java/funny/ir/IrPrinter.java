package funny.ir;

import funny.ir.Ir.Instruction;
import java.util.List;

public final class IrPrinter {
    private IrPrinter() {}

    public static String print(IrProgram program) {
        var out = new StringBuilder();
        for (IrFunction function : program.functions()) {
            out.append("function ").append(function.name()).append('(')
                    .append(String.join(", ", function.parameters())).append(") returns (")
                    .append(String.join(", ", function.returns())).append(")");
            if (!function.locals().isEmpty()) out.append(" uses ").append(String.join(", ", function.locals()));
            out.append(" {\n");
            for (Instruction instruction : function.instructions()) {
                if (instruction instanceof Ir.Label) out.append(instruction).append('\n');
                else out.append("  ").append(instruction).append('\n');
            }
            out.append("}\n\n");
        }
        return out.toString();
    }

    public static int instructionCount(IrFunction function) {
        return (int) function.instructions().stream().filter(instruction -> !(instruction instanceof Ir.Label)).count();
    }

    public static int temporaryCount(IrFunction function) {
        return (int) function.instructions().stream()
                .flatMap(instruction -> java.util.stream.Stream.concat(instruction.defs().stream(), instruction.uses().stream()))
                .filter(Ir.Temporary.class::isInstance).distinct().count();
    }
}
