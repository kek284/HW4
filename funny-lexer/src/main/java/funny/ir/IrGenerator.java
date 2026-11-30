package funny.ir;

import funny.parser.Ast;
import funny.parser.Ast.*;
import funny.semantic.Type;
import funny.semantic.TypeCheckResult;
import funny.ir.Ir.*;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class IrGenerator {
    private TypeCheckResult checked;
    private final List<Instruction> output = new ArrayList<>();
    private final Map<String, Integer> returnArities = new LinkedHashMap<>();

    private int nextTemp;
    private int nextLabel;

    public IrProgram generate(TypeCheckResult checked) {
        if (!checked.success()) throw new IllegalArgumentException("Cannot generate IR for a program with semantic errors");
        this.checked = checked;
        returnArities.clear();

        for (Function function : checked.program().functions())
            returnArities.putIfAbsent(function.name(), function.returns().size());

        var functions = new ArrayList<IrFunction>();
        for (Function function : checked.program().functions()) functions.add(generateFunction(function));

        return new IrProgram(functions);
    }

    private IrFunction generateFunction(Function function) {
        output.clear();
        nextTemp = 0;
        nextLabel = 0;

        if (function.requires() != null) emit(new Check("assert", expression(function.requires())));
        block(function.body());

        if (function.ensures() != null) emit(new Check("assert", expression(function.ensures())));
        emit(new Return(function.returns().stream().map(v -> (Operand) new Ir.Variable(v.name())).toList()));

        return new IrFunction(function.name(), names(function.parameters()), names(function.returns()),
                names(function.locals()), nextTemp, output);
    }

    private List<String> names(List<Ast.Variable> variables) {
        return variables.stream().map(Ast.Variable::name).toList();
    }

    private void block(Block block) {
        for (Statement statement : block.statements()) statement(statement);
    }

    private void statement(Statement statement) {
        if (statement instanceof Block nested) {
            block(nested);
        } else if (statement instanceof Assign assignment) {
            if (assignment.targets().size() == 1) {
                Operand value = expression(assignment.value());
                emit(new Move(new Ir.Variable(assignment.targets().getFirst()), value));
            } else {
                if (!(assignment.value() instanceof Ast.Call call))
                    throw new IllegalStateException("Tuple assignment must contain a function call");
                List<Type> resultTypes = checked.multiResultTypes().get(call);
                
                if (resultTypes == null || resultTypes.size() != assignment.targets().size())
                    throw new IllegalStateException("Missing or inconsistent tuple call annotation at " + call.position());
                List<Operand> args = call.arguments().stream().map(this::expression).toList();
                List<Operand> results = resultTypes.stream().map(ignored -> (Operand) temp()).toList();
                emit(new Ir.Call(results, call.name(), args));

                for (int i = 0; i < results.size(); i++)
                    emit(new Move(new Ir.Variable(assignment.targets().get(i)), results.get(i)));
            }
        } else if (statement instanceof If conditional) {
            lowerIf(conditional);
        } else if (statement instanceof While loop) {
            lowerWhile(loop);
        } else if (statement instanceof Assert assertion) {
            emit(new Check("assert", expression(assertion.predicate())));
        } else if (statement instanceof Assume assumption) {
            emit(new Check("assume", expression(assumption.predicate())));
        } else {
            throw new IllegalArgumentException("Unsupported statement: " + statement.getClass().getSimpleName());
        }
    }

    private void lowerIf(If conditional) {
        Operand condition = expression(conditional.condition());

        String thenLabel = label("if_then");
        String elseLabel = label("if_else");
        String endLabel = label("if_end");
        emit(new Branch(condition, thenLabel, conditional.elseBranch() == null ? endLabel : elseLabel));
        emit(new Label(thenLabel));
        block(conditional.thenBranch());
        emit(new Jump(endLabel));

        if (conditional.elseBranch() != null) {
            emit(new Label(elseLabel));
            block(conditional.elseBranch());
            emit(new Jump(endLabel));
        }
        emit(new Label(endLabel));
    }

    private void lowerWhile(While loop) {
        String head = label("while_head");
        String body = label("while_body");
        String exit = label("while_exit");
        emit(new Label(head));

        if (loop.invariant() != null) emit(new Check("assert", expression(loop.invariant())));
        Operand condition = expression(loop.condition());
        emit(new Branch(condition, body, exit));
        emit(new Label(body));
        block(loop.body());

        if (loop.invariant() != null) emit(new Check("assert", expression(loop.invariant())));
        emit(new Jump(head));
        emit(new Label(exit));
    }

    private Operand expression(Expression expression) {
        if (expression instanceof IntegerLiteral integer)
            return new Literal(new BigInteger(integer.value()));
        if (expression instanceof BooleanLiteral bool)
            return new Literal(bool.value());
        if (expression instanceof Name name)
            return new Ir.Variable(name.name());
        if (expression instanceof Unary unary) {
            Operand operand = expression(unary.operand());
            Temporary destination = temp();
            emit(new UnaryOp(destination, unary.operator(), operand));
            return destination;
        }
        if (expression instanceof Binary binary) {
            if (binary.operator().equals("and") || binary.operator().equals("or") || binary.operator().equals("->"))
                return logicalExpression(binary);

            Operand left = expression(binary.left());
            Operand right = expression(binary.right());
            Temporary destination = temp();
            emit(new BinaryOp(destination, binary.operator(), left, right));
            return destination;
        }
        if (expression instanceof Ast.Call call) {
            if (checked.expressionTypes().get(call) == Type.TUPLE)
                throw new IllegalStateException("Multi-result call used as a scalar expression at " + call.position());

            int arity = call.name().equals("length") ? 1 : returnArities.getOrDefault(call.name(), 0);
            if (arity != 1) throw new IllegalStateException("Expected a single-result call at " + call.position());
            List<Operand> args = call.arguments().stream().map(this::expression).toList();
            Temporary destination = temp();
            emit(new Ir.Call(List.of(destination), call.name(), args));
            return destination;
        }
        if (expression instanceof ArrayRead read) {
            Operand array = expression(read.array());
            Operand index = expression(read.index());
            Temporary destination = temp();
            emit(new ArrayLoad(destination, array, index));
            return destination;
        }
        if (expression instanceof ArraySet set) {
            Operand array = expression(set.array());
            Operand index = expression(set.index());
            Operand value = expression(set.value());
            Temporary destination = temp();
            emit(new ArrayUpdate(destination, array, index, value));
            return destination;
        }
        throw new IllegalArgumentException("Unsupported expression: " + expression.getClass().getSimpleName());
    }

    private Operand logicalExpression(Binary binary) {
        Operand left = expression(binary.left());

        Temporary destination = temp();
        String rightLabel = label("logic_rhs");
        String shortLabel = label("logic_short");
        String endLabel = label("logic_end");
        boolean shortValue = !binary.operator().equals("and");
        
        if (binary.operator().equals("and") || binary.operator().equals("->"))
            emit(new Branch(left, rightLabel, shortLabel));
        else emit(new Branch(left, shortLabel, rightLabel));
        
        emit(new Label(shortLabel));
        emit(new Move(destination, new Literal(shortValue)));
        emit(new Jump(endLabel));

        emit(new Label(rightLabel));
        Operand right = expression(binary.right());
        emit(new Move(destination, right));
        emit(new Jump(endLabel));

        emit(new Label(endLabel));
        return destination;
    }

    private Temporary temp() { return new Temporary(nextTemp++); }
    private String label(String prefix) { return prefix + "_" + nextLabel++; }
    private void emit(Instruction instruction) { output.add(instruction); }
}
