package funny.ir;

import funny.ir.Ir.*;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class IrOptimizer {
    public record Options(boolean constantPropagation, boolean algebraicSimplification, boolean deadCodeElimination) {
        public static Options all() {
            return new Options(true, true, true);
        }
    }

    public IrProgram optimize(IrProgram program, Options options) {
        return new IrProgram(program.functions().stream().map(function -> optimize(function, options)).toList());
    }

    public IrFunction optimize(IrFunction function, Options options) {
        if (!options.constantPropagation() && !options.algebraicSimplification() && !options.deadCodeElimination())
            return function;
        
        ControlFlowGraph cfg = ControlFlowGraph.build(function);
        if (options.constantPropagation() || options.algebraicSimplification()) {
            var rewritten = new ArrayList<Instruction>();
            for (BasicBlock block : cfg.blocks()) {
                appendLabels(rewritten, block);
                rewritten.addAll(optimizeBlock(block.instructions(), options));
            }
            cfg = ControlFlowGraph.build(function.withInstructions(rewritten));
        }
        cfg = ControlFlowGraph.build(cfg.reachableFunction());
        if (options.deadCodeElimination()) {
            Liveness.Result live = Liveness.analyze(cfg);
            var rewritten = new ArrayList<Instruction>();
            
            for (BasicBlock block : cfg.blocks()) {
                appendLabels(rewritten, block);
                Set<Operand> liveNow = new LinkedHashSet<>(live.liveOut().get(block.index()));
                List<Instruction> keptReverse = new ArrayList<>();
                List<Instruction> instructions = block.instructions();
                
                for (int i = instructions.size() - 1; i >= 0; i--) {
                    Instruction instruction = instructions.get(i);
                    List<Operand> defs = instruction.defs();
                    boolean dead = !instruction.hasSideEffects() && !defs.isEmpty()
                            && defs.stream().noneMatch(liveNow::contains);

                    if (dead) continue;

                    liveNow.removeAll(defs);
                    liveNow.addAll(instruction.uses());
                    keptReverse.add(instruction);
                }

                for (int i = keptReverse.size() - 1; i >= 0; i--) rewritten.add(keptReverse.get(i));
            }
            cfg = ControlFlowGraph.build(function.withInstructions(rewritten));
        }
        return function.withInstructions(cfg.toInstructions());
    }

    private void appendLabels(List<Instruction> target, BasicBlock block) {
        if (block.labels().isEmpty()) target.add(new Label(block.label()));
        else block.labels().forEach(label -> target.add(new Label(label)));
    }

    private List<Instruction> optimizeBlock(List<Instruction> instructions, Options options) {
        Map<Operand, Literal> constants = new HashMap<>();
        var result = new ArrayList<Instruction>();
        
        for (Instruction instruction : instructions) {
            if (instruction instanceof Move move) {
                Operand source = resolve(move.source(), constants, options.constantPropagation());
                constants.remove(move.destination());

                if (move.destination().equals(source)) continue;

                result.add(new Move(move.destination(), source));
                remember(move.destination(), source, constants, options.constantPropagation());
            } else if (instruction instanceof UnaryOp unary) {
                Operand operand = resolve(unary.operand(), constants, options.constantPropagation());
                Literal folded = options.constantPropagation() ? foldUnary(unary.operator(), operand) : null;
                constants.remove(unary.destination());

                if (folded != null) {
                    result.add(new Move(unary.destination(), folded));
                    constants.put(unary.destination(), folded);

                } else result.add(new UnaryOp(unary.destination(), unary.operator(), operand));
            } else if (instruction instanceof BinaryOp binary) {
                
                Operand left = resolve(binary.left(), constants, options.constantPropagation());
                Operand right = resolve(binary.right(), constants, options.constantPropagation());
                Literal folded = options.constantPropagation() ? foldBinary(binary.operator(), left, right) : null;
                Operand simplified = folded != null ? folded
                        : options.algebraicSimplification() ? simplify(binary.operator(), left, right) : null;
                constants.remove(binary.destination());

                if (simplified != null) {
                    result.add(new Move(binary.destination(), simplified));
                    remember(binary.destination(), simplified, constants, options.constantPropagation());

                } else result.add(new BinaryOp(binary.destination(), binary.operator(), left, right));
            } else if (instruction instanceof ArrayLoad load) {
                constants.remove(load.destination());
                result.add(new ArrayLoad(load.destination(), resolve(load.array(), constants, options.constantPropagation()),
                        resolve(load.index(), constants, options.constantPropagation())));

            } else if (instruction instanceof ArrayUpdate update) {
                constants.remove(update.destination());
                result.add(new ArrayUpdate(update.destination(), resolve(update.array(), constants, options.constantPropagation()),
                        resolve(update.index(), constants, options.constantPropagation()),
                        resolve(update.value(), constants, options.constantPropagation())));

            } else if (instruction instanceof Call call) {
                call.defs().forEach(constants::remove);
                result.add(new Call(call.destinations(), call.function(), call.arguments().stream()
                        .map(argument -> resolve(argument, constants, options.constantPropagation())).toList()));

            } else if (instruction instanceof Branch branch) {
                Operand condition = resolve(branch.condition(), constants, options.constantPropagation());

                if (options.constantPropagation() && condition instanceof Literal literal && literal.value() instanceof Boolean bool)
                    result.add(new Jump(bool ? branch.whenTrue() : branch.whenFalse()));
                else result.add(new Branch(condition, branch.whenTrue(), branch.whenFalse()));

            } else if (instruction instanceof Check check) {
                result.add(new Check(check.kind(), resolve(check.condition(), constants, options.constantPropagation())));

            } else if (instruction instanceof Return ret) {
                result.add(new Return(ret.values().stream().map(value -> resolve(value, constants, options.constantPropagation())).toList()));

            } else result.add(instruction);
        }
        return result;
    }

    private Operand resolve(Operand operand, Map<Operand, Literal> constants, boolean enabled) {
        Literal constant = enabled ? constants.get(operand) : null;
        return constant == null ? operand : constant;
    }

    private void remember(Operand destination, Operand source, Map<Operand, Literal> constants, boolean enabled) {
        if (enabled && source instanceof Literal literal) constants.put(destination, literal);
    }

    private Literal foldUnary(String operator, Operand operand) {
        if (!(operand instanceof Literal literal)) return null;

        if (operator.equals("-") && literal.value() instanceof BigInteger integer) return new Literal(integer.negate());
        if (operator.equals("not") && literal.value() instanceof Boolean bool) return new Literal(!bool);

        return null;
    }

    private Literal foldBinary(String operator, Operand left, Operand right) {
        if (!(left instanceof Literal l) || !(right instanceof Literal r)) return null;

        if (l.value() instanceof BigInteger a && r.value() instanceof BigInteger b) {
            return switch (operator) {
                case "+" -> new Literal(a.add(b));
                case "-" -> new Literal(a.subtract(b));
                case "*" -> new Literal(a.multiply(b));
                case "/" -> b.signum() == 0 ? null : new Literal(a.divide(b));
                case "<" -> new Literal(a.compareTo(b) < 0);
                case "<=" -> new Literal(a.compareTo(b) <= 0);
                case ">" -> new Literal(a.compareTo(b) > 0);
                case ">=" -> new Literal(a.compareTo(b) >= 0);
                case "==" -> new Literal(a.equals(b));
                case "!=" -> new Literal(!a.equals(b));
                default -> null;
            };
        }
        if (l.value() instanceof Boolean a && r.value() instanceof Boolean b) {
            return switch (operator) {
                case "and" -> new Literal(a && b);
                case "or" -> new Literal(a || b);
                case "->" -> new Literal(!a || b);
                case "==" -> new Literal(a.equals(b));
                case "!=" -> new Literal(!a.equals(b));
                default -> null;
            };
        }
        return null;
    }

    private Operand simplify(String operator, Operand left, Operand right) {
        Literal zero = new Literal(BigInteger.ZERO), one = new Literal(BigInteger.ONE);
        Literal trueValue = new Literal(true), falseValue = new Literal(false);
        
        if (operator.equals("+") && right.equals(zero) || operator.equals("-") && right.equals(zero)
                || operator.equals("*") && right.equals(one) || operator.equals("/") && right.equals(one)) return left;
        if (operator.equals("+") && left.equals(zero) || operator.equals("*") && left.equals(one)) return right;
        if (operator.equals("*") && (left.equals(zero) || right.equals(zero))) return zero;
        if (operator.equals("and")) {
            if (left.equals(trueValue)) return right;
            if (right.equals(trueValue)) return left;
            if (left.equals(falseValue) || right.equals(falseValue)) return falseValue;
        }
        if (operator.equals("or")) {
            if (left.equals(falseValue)) return right;
            if (right.equals(falseValue)) return left;
            if (left.equals(trueValue) || right.equals(trueValue)) return trueValue;
        }
        if (operator.equals("->")) {
            if (left.equals(falseValue) || right.equals(trueValue)) return trueValue;
            if (left.equals(trueValue)) return right;
        }
        if (left.equals(right)) {
            return switch (operator) {
                case "==", "<=", ">=" -> trueValue;
                case "!=", "<", ">" -> falseValue;
                default -> null;
            };
        }
        return null;
    }
}
