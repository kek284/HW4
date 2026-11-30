package funny.ir;

import java.math.BigInteger;
import java.util.List;

public final class Ir {
    private Ir() {}

    public sealed interface Operand permits Variable, Temporary, Literal {}

    public record Variable(String name) implements Operand {
        @Override public String toString() { return name; }
    }

    public record Temporary(int id) implements Operand {
        @Override public String toString() { return "t" + id; }
    }

    public record Literal(Object value) implements Operand {
        public Literal {
            if (!(value instanceof BigInteger || value instanceof Boolean))
                throw new IllegalArgumentException("IR literal must be an integer or boolean");
        }
        public static Literal integer(String value) { return new Literal(new BigInteger(value)); }
        @Override public String toString() { return value.toString(); }
    }

    public sealed interface Instruction permits Label, Move, UnaryOp, BinaryOp, ArrayLoad,
            ArrayUpdate, Call, Branch, Jump, Check, Return {
        default List<Operand> defs() { return List.of(); }
        default List<Operand> uses() { return List.of(); }
        default boolean hasSideEffects() { return false; }
        default boolean isTerminator() { return false; }
    }

    public record Label(String name) implements Instruction {
        @Override public String toString() { return name + ":"; }
    }

    public record Move(Operand destination, Operand source) implements Instruction {
        @Override public List<Operand> defs() { return List.of(destination); }
        @Override public List<Operand> uses() { return List.of(source); }
        @Override public String toString() { return destination + " = " + source; }
    }

    public record UnaryOp(Operand destination, String operator, Operand operand) implements Instruction {
        @Override public List<Operand> defs() { return List.of(destination); }
        @Override public List<Operand> uses() { return List.of(operand); }
        @Override public String toString() { return destination + " = " + operator + " " + operand; }
    }

    public record BinaryOp(Operand destination, String operator, Operand left, Operand right) implements Instruction {
        @Override public List<Operand> defs() { return List.of(destination); }
        @Override public List<Operand> uses() { return List.of(left, right); }
        @Override public boolean hasSideEffects() { return operator.equals("/"); }
        @Override public String toString() { return destination + " = " + left + " " + operator + " " + right; }
    }

    public record ArrayLoad(Operand destination, Operand array, Operand index) implements Instruction {
        @Override public List<Operand> defs() { return List.of(destination); }
        @Override public List<Operand> uses() { return List.of(array, index); }
        @Override public boolean hasSideEffects() { return true; }
        @Override public String toString() { return destination + " = " + array + "[" + index + "]"; }
    }

    public record ArrayUpdate(Operand destination, Operand array, Operand index, Operand value) implements Instruction {
        @Override public List<Operand> defs() { return List.of(destination); }
        @Override public List<Operand> uses() { return List.of(array, index, value); }
        @Override public boolean hasSideEffects() { return true; }
        @Override public String toString() { return destination + " = update " + array + "[" + index + "] with " + value; }
    }

    public record Call(List<Operand> destinations, String function, List<Operand> arguments) implements Instruction {
        public Call { destinations = List.copyOf(destinations); arguments = List.copyOf(arguments); }
        @Override public List<Operand> defs() { return destinations; }
        @Override public List<Operand> uses() { return arguments; }
        @Override public boolean hasSideEffects() { return true; }
        @Override public String toString() {
            String lhs = destinations.isEmpty() ? "" : String.join(", ", destinations.stream().map(Object::toString).toList()) + " = ";
            return lhs + "call " + function + "(" + String.join(", ", arguments.stream().map(Object::toString).toList()) + ")";
        }
    }

    public record Branch(Operand condition, String whenTrue, String whenFalse) implements Instruction {
        @Override public List<Operand> uses() { return List.of(condition); }
        @Override public boolean isTerminator() { return true; }
        @Override public String toString() { return "branch " + condition + " ? " + whenTrue + " : " + whenFalse; }
    }

    public record Jump(String target) implements Instruction {
        @Override public boolean isTerminator() { return true; }
        @Override public String toString() { return "jump " + target; }
    }

    public record Check(String kind, Operand condition) implements Instruction {
        @Override public List<Operand> uses() { return List.of(condition); }
        @Override public boolean hasSideEffects() { return true; }
        @Override public String toString() { return kind + " " + condition; }
    }

    public record Return(List<Operand> values) implements Instruction {
        public Return { values = List.copyOf(values); }
        @Override public List<Operand> uses() { return values; }
        @Override public boolean hasSideEffects() { return true; }
        @Override public boolean isTerminator() { return true; }
        @Override public String toString() { return "return" + (values.isEmpty() ? "" : " " + String.join(", ", values.stream().map(Object::toString).toList())); }
    }
}
