package funny.ir;

import java.util.List;

public record IrProgram(List<IrFunction> functions) {
    public IrProgram { functions = List.copyOf(functions); }
}
