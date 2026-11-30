package funny;

import funny.dfa.DfaBuilder;
import funny.dfa.DfaMinimizer;
import funny.ir.BasicBlock;
import funny.ir.ControlFlowGraph;
import funny.ir.InterferenceGraph;
import funny.ir.Ir;
import funny.ir.IrFunction;
import funny.ir.IrGenerator;
import funny.ir.IrOptimizer;
import funny.ir.IrProgram;
import funny.ir.Liveness;
import funny.lexer.Lexer;
import funny.lexer.SourcePosition;
import funny.nfa.NfaBuilder;
import funny.parser.Parser;
import funny.semantic.TypeCheckResult;
import funny.semantic.TypeChecker;
import funny.token.TokenSpecs;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IrPipelineTest {
    private TypeCheckResult compile(String source) {
        var nfa = new NfaBuilder().buildAll(TokenSpecs.create());
        var dfa = new DfaMinimizer().minimize(new DfaBuilder().build(nfa));
        var parsed = new Parser(new Lexer(dfa).tokenize(source), SourcePosition.endOf(source)).parse();
        assertTrue(parsed.success(), parsed.diagnostics().toString());
        var checked = new TypeChecker().check(parsed.program());
        assertTrue(checked.success(), checked.diagnostics().toString());
        return checked;
    }

    @Test void lowersArithmeticCallsArraysContractsAndReturns() {
        var checked = compile("function inc(x:int) returns y:int { y = x + 1; } "
                + "function f(a:int[], i:int) requires i >= 0 returns r:int ensures r >= 0 uses copy, value { "
                + "copy = a; value = copy[i]; copy[i] = inc(value); r = inc(copy[i]); }");
        IrProgram ir = new IrGenerator().generate(checked);
        List<Ir.Instruction> instructions = ir.functions().get(1).instructions();
        assertTrue(instructions.stream().anyMatch(Ir.Check.class::isInstance));
        assertTrue(instructions.stream().anyMatch(Ir.ArrayLoad.class::isInstance));
        assertTrue(instructions.stream().anyMatch(Ir.ArrayUpdate.class::isInstance));
        assertTrue(instructions.stream().anyMatch(Ir.Call.class::isInstance));
        assertTrue(instructions.getLast() instanceof Ir.Return);
    }

    @Test void lowersTupleCallsToSeveralTemporaryResults() {
        var checked = compile("function pair(a:int) returns x:int, y:int { x = a; y = a + 1; } "
                + "function use(a:int) returns r:int uses x,y { x,y = pair(a); r = x + y; }");
        IrFunction function = new IrGenerator().generate(checked).functions().get(1);
        Ir.Call call = function.instructions().stream().filter(Ir.Call.class::isInstance)
                .map(Ir.Call.class::cast).findFirst().orElseThrow();
        assertEquals(2, call.destinations().size());
        assertTrue(call.destinations().stream().allMatch(Ir.Temporary.class::isInstance));
    }

    @Test void buildsBranchAndLoopEdgesInCfg() {
        var checked = compile("function control(n:int) returns result:int uses i { i = 0; "
                + "while (i < n) invariant i >= 0 { i = i + 1; } "
                + "if (i == n) { result = i; } else { result = 0; } }");
        IrFunction function = new IrGenerator().generate(checked).functions().getFirst();
        ControlFlowGraph cfg = ControlFlowGraph.build(function);
        assertTrue(cfg.blocks().size() >= 6);
        assertTrue(cfg.blocks().stream().anyMatch(block -> block.instructions().stream().anyMatch(Ir.Branch.class::isInstance)));
        assertTrue(cfg.blocks().stream().anyMatch(block -> block.successors().contains(block.index()))
                || hasBackEdge(cfg));
        assertTrue(cfg.toDot().startsWith("digraph \"CFG_control\""));
    }

    private boolean hasBackEdge(ControlFlowGraph cfg) {
        return cfg.blocks().stream().anyMatch(block -> block.successors().stream().anyMatch(next -> next <= block.index()));
    }

    @Test void foldsConstantsAndRemovesDeadTemporaries() {
        IrProgram before = new IrGenerator().generate(compile(
                "function calc() returns r:int uses x,y { x = 2 + 3; y = x * 1; r = y; }"));
        IrProgram after = new IrOptimizer().optimize(before, IrOptimizer.Options.all());
        IrFunction original = before.functions().getFirst(), optimized = after.functions().getFirst();
        assertTrue(IrPrinterCount(original) > IrPrinterCount(optimized));
        Ir.Return ret = (Ir.Return) optimized.instructions().getLast();
        assertEquals(new BigInteger("5"), ((Ir.Literal) ret.values().getFirst()).value());
    }

    @Test void removesUnreachableBlocksAfterFoldingConstantBranches() {
        IrProgram before = new IrGenerator().generate(compile(
                "function side() returns x:int { x = 1; } "
                        + "function choose() returns r:int uses unused { "
                        + "if (false) { unused = side(); } else { r = 7; } }"));
        IrFunction original = before.functions().get(1);
        assertTrue(original.instructions().stream().anyMatch(Ir.Call.class::isInstance));

        IrFunction optimized = new IrOptimizer().optimize(before, IrOptimizer.Options.all()).functions().get(1);

        assertFalse(optimized.instructions().stream().anyMatch(Ir.Call.class::isInstance));
        assertEquals(List.of(BigInteger.valueOf(7)), execute(optimized));
    }

    private int IrPrinterCount(IrFunction function) {
        return funny.ir.IrPrinter.instructionCount(function);
    }

    @Test void dceKeepsValuesUsedInSuccessorBlocksAndCallsWithEffects() {
        IrProgram branch = new IrGenerator().generate(compile(
                "function branch() returns r:int uses saved,flag { saved = 4; flag = true; "
                        + "if (flag) { r = saved; } else { r = 0; } }"));
        IrFunction optimizedBranch = new IrOptimizer().optimize(branch, IrOptimizer.Options.all()).functions().getFirst();
        assertTrue(optimizedBranch.instructions().stream().anyMatch(i -> i instanceof Ir.Move move
                && move.destination().equals(new Ir.Variable("saved"))));

        IrProgram calls = new IrGenerator().generate(compile("function side() returns x:int { x = 1; } "
                + "function use() returns r:int uses unused { unused = side(); r = 0; }"));
        IrFunction optimizedCalls = new IrOptimizer().optimize(calls, IrOptimizer.Options.all()).functions().get(1);
        assertTrue(optimizedCalls.instructions().stream().anyMatch(Ir.Call.class::isInstance));
    }

    @Test void dceKeepsPotentiallyTrappingOperations() {
        IrProgram program = new IrGenerator().generate(compile(
                "function f() returns r:int uses unused { unused = 1 / 0; r = 0; }"));
        IrFunction optimized = new IrOptimizer().optimize(program, IrOptimizer.Options.all()).functions().getFirst();
        assertTrue(optimized.instructions().stream().anyMatch(i -> i instanceof Ir.BinaryOp op && op.operator().equals("/")));
    }

    @Test void computesLivenessInterferenceAndGreedyColors() {
        IrFunction function = new IrGenerator().generate(compile(
                "function calc(a:int,b:int,c:int,d:int) returns r:int { r = (a + b) * (c + d); }"))
                .functions().getFirst();
        InterferenceGraph graph = Liveness.interference(ControlFlowGraph.build(function));
        assertTrue(graph.nodeCount() >= 3);
        assertTrue(graph.edgeCount() >= 1);
        assertTrue(graph.colorCount() >= 2);
        var coloring = graph.greedyColor();
        graph.edges().forEach((node, neighbours) -> neighbours.forEach(neighbour ->
                assertNotEquals(coloring.get(node), coloring.get(neighbour))));
    }

    @Test void disabledOptimizationsLeaveInstructionsUnchanged() {
        IrFunction original = new IrGenerator().generate(compile("function f() returns r:int { r = 1 + 2; }"))
                .functions().getFirst();
        IrFunction result = new IrOptimizer().optimize(original, new IrOptimizer.Options(false, false, false));
        assertEquals(original.instructions(), result.instructions());
    }

    @Test void optimizedAndUnoptimizedControlFlowReturnTheSameValues() {
        IrProgram before = new IrGenerator().generate(compile(
                "function sum(n:int) returns r:int uses i,total { i = 0; total = 0; "
                        + "while (i < n) invariant i >= 0 and total >= 0 { total = total + i; i = i + 1; } "
                        + "r = total; }"));
        IrProgram after = new IrOptimizer().optimize(before, IrOptimizer.Options.all());
        for (int input : List.of(0, 1, 2, 7)) {
            assertEquals(execute(before.functions().getFirst(), BigInteger.valueOf(input)),
                    execute(after.functions().getFirst(), BigInteger.valueOf(input)), "input n=" + input);
        }
        assertEquals(List.of(BigInteger.valueOf(21)), execute(after.functions().getFirst(), BigInteger.valueOf(7)));
    }

    @Test void logicalOperatorsShortCircuitPotentiallyTrappingExpressions() {
        IrProgram before = new IrGenerator().generate(compile(
                "function guarded() returns r:int uses x { x = 0; "
                        + "if (false and (1 / x == 0)) { r = 1; } else { r = 2; } }"));
        IrProgram after = new IrOptimizer().optimize(before, IrOptimizer.Options.all());
        assertEquals(List.of(BigInteger.valueOf(2)), execute(before.functions().getFirst()));
        assertEquals(execute(before.functions().getFirst()), execute(after.functions().getFirst()));
    }

    @Test void optimizedArrayUpdatesAndFunctionCallsKeepTheirResults() {
        IrProgram before = new IrGenerator().generate(compile(
                "function inc(x:int) returns y:int { y = x + 1; } "
                        + "function update_first(a:int[]) returns r:int uses copy { "
                        + "copy = a; copy[0] = inc(copy[0]); r = copy[0]; }"));
        IrProgram after = new IrOptimizer().optimize(before, IrOptimizer.Options.all());
        List<Object> input = List.of(BigInteger.valueOf(4), BigInteger.valueOf(9));

        assertEquals(List.of(BigInteger.valueOf(5)),
                execute(before, before.functions().get(1), input));
        assertEquals(execute(before, before.functions().get(1), input),
                execute(after, after.functions().get(1), input));
    }

    private List<Object> execute(IrFunction function, Object... arguments) {
        return execute(List.of(function), function, arguments);
    }

    private List<Object> execute(IrProgram program, IrFunction function, Object... arguments) {
        return execute(program.functions(), function, arguments);
    }

    private List<Object> execute(List<IrFunction> functions, IrFunction function, Object... arguments) {
        Map<Ir.Operand, Object> values = new HashMap<>();
        assertEquals(function.parameters().size(), arguments.length);
        for (int i = 0; i < arguments.length; i++)
            values.put(new Ir.Variable(function.parameters().get(i)), arguments[i]);
        Map<String, Integer> labels = new HashMap<>();
        for (int i = 0; i < function.instructions().size(); i++)
            if (function.instructions().get(i) instanceof Ir.Label label) labels.put(label.name(), i);

        int pc = 0, steps = 0;
        while (pc < function.instructions().size()) {
            if (++steps > 10_000) throw new AssertionError("IR execution exceeded the step limit");
            Ir.Instruction instruction = function.instructions().get(pc++);
            if (instruction instanceof Ir.Label) continue;
            if (instruction instanceof Ir.Move move) {
                values.put(move.destination(), value(move.source(), values));
            } else if (instruction instanceof Ir.UnaryOp unary) {
                Object operand = value(unary.operand(), values);
                Object result = unary.operator().equals("-")
                        ? ((BigInteger) operand).negate() : !((Boolean) operand);
                values.put(unary.destination(), result);
            } else if (instruction instanceof Ir.BinaryOp binary) {
                values.put(binary.destination(), binary(binary.operator(), value(binary.left(), values), value(binary.right(), values)));
            } else if (instruction instanceof Ir.Branch branch) {
                String target = (Boolean) value(branch.condition(), values) ? branch.whenTrue() : branch.whenFalse();
                pc = labels.get(target);
            } else if (instruction instanceof Ir.Jump jump) {
                pc = labels.get(jump.target());
            } else if (instruction instanceof Ir.Check check) {
                boolean condition = (Boolean) value(check.condition(), values);
                assertTrue(condition, check.kind() + " failed in interpreted IR");
            } else if (instruction instanceof Ir.ArrayLoad load) {
                List<?> array = (List<?>) value(load.array(), values);
                int index = ((BigInteger) value(load.index(), values)).intValueExact();
                values.put(load.destination(), array.get(index));
            } else if (instruction instanceof Ir.ArrayUpdate update) {
                List<?> array = (List<?>) value(update.array(), values);
                int index = ((BigInteger) value(update.index(), values)).intValueExact();
                var changed = new java.util.ArrayList<Object>(array);
                changed.set(index, value(update.value(), values));
                values.put(update.destination(), List.copyOf(changed));
            } else if (instruction instanceof Ir.Call call) {
                List<Object> argumentsToCall = call.arguments().stream().map(argument -> value(argument, values)).toList();
                List<Object> results;
                if (call.function().equals("length")) {
                    results = List.of(BigInteger.valueOf(((List<?>) argumentsToCall.getFirst()).size()));
                } else {
                    IrFunction callee = functions.stream().filter(candidate -> candidate.name().equals(call.function()))
                            .findFirst().orElseThrow(() -> new AssertionError("unknown function " + call.function()));
                    results = execute(functions, callee, argumentsToCall.toArray());
                }
                assertEquals(call.destinations().size(), results.size());
                for (int i = 0; i < results.size(); i++) values.put(call.destinations().get(i), results.get(i));
            } else if (instruction instanceof Ir.Return ret) {
                return ret.values().stream().map(operand -> value(operand, values)).toList();
            } else {
                fail("Interpreter does not support " + instruction.getClass().getSimpleName());
            }
        }
        throw new AssertionError("IR function ended without return");
    }

    private Object value(Ir.Operand operand, Map<Ir.Operand, Object> values) {
        if (operand instanceof Ir.Literal literal) return literal.value();
        assertTrue(values.containsKey(operand), "undefined IR operand " + operand);
        return values.get(operand);
    }

    private Object binary(String op, Object left, Object right) {
        if (left instanceof BigInteger a && right instanceof BigInteger b) return switch (op) {
            case "+" -> a.add(b); case "-" -> a.subtract(b); case "*" -> a.multiply(b); case "/" -> a.divide(b);
            case "<" -> a.compareTo(b) < 0; case "<=" -> a.compareTo(b) <= 0;
            case ">" -> a.compareTo(b) > 0; case ">=" -> a.compareTo(b) >= 0;
            case "==" -> a.equals(b); case "!=" -> !a.equals(b);
            default -> throw new AssertionError("unknown integer operator " + op);
        };
        if (left instanceof Boolean a && right instanceof Boolean b) return switch (op) {
            case "and" -> a && b; case "or" -> a || b; case "->" -> !a || b;
            case "==" -> a.equals(b); case "!=" -> !a.equals(b);
            default -> throw new AssertionError("unknown boolean operator " + op);
        };
        throw new AssertionError("incompatible interpreted operands");
    }
}
