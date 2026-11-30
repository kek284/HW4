package funny.semantic;

import funny.parser.Ast;
import funny.parser.Ast.*;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TypeChecker {
    private record Signature(List<Type> parameters, List<Type> returns) {}

    private record Symbol(Type type, boolean inferred, boolean parameter) {}

    private final List<SemanticDiagnostic> diagnostics = new ArrayList<>();
    private final Map<Expression, Type> expressionTypes = new IdentityHashMap<>()/*два разных узла не считаются одним ключом даже если их поля одинаковы */;
    private final Map<Call, List<Type>> multiResultTypes = new IdentityHashMap<>();
    private final Map<String, Signature> functions = new LinkedHashMap<>()/*сохраняет порядок */;
    private final Map<String, Map<String, Type>> inferredLocals = new LinkedHashMap<>();
    private final ArrayDeque<Map<String, Symbol>> scopes = new ArrayDeque<>();/*стек таблиц имен(области видимости) */
    private Map<String, Type> currentInferred;

    public TypeCheckResult check(Program program) {
        diagnostics.clear(); 
        expressionTypes.clear(); 
        multiResultTypes.clear();
        functions.clear(); 
        inferredLocals.clear();

        for (Function function : program.functions()) {//сигнатура функции
            Signature signature = new Signature(function.parameters()
            .stream()
            .map(v -> annotation(v.type(), v.position()))
            .toList(),
            function.returns()
                .stream()
                .map(v -> annotation(v.type(), v.position()))
                .toList());
            
            if (functions.putIfAbsent(function.name(), signature) != null)
                error(function.position(), "Повторное объявление функции '" + function.name() + "'");
        }

        for (Function function : program.functions()) checkFunction(function);//тело функции
        return new TypeCheckResult(program, diagnostics, expressionTypes, inferredLocals, multiResultTypes);
    }

    private void checkFunction(Function f) {//проверка тела функции
        scopes.clear(); //удаляем области видимости предыд функции
        scopes.push(new LinkedHashMap<>());
        currentInferred = new LinkedHashMap<>();
        inferredLocals.put(f.name(), currentInferred);//сохраняем в общей таблице созданную карту выведенных лок пер

        for (Variable v : f.parameters())
            declare(v, annotation(v.type(), v.position()), false, true);
        if (f.requires() != null) require(type(f.requires()), Type.BOOL, f.requires().position(), "requires должен иметь тип bool");

        for (Variable v : f.returns()) declare(v, annotation(v.type(), v.position()), false, false);
        if (f.ensures() != null) require(type(f.ensures()), Type.BOOL, f.ensures().position(), "ensures должен иметь тип bool");

        for (Variable v : f.locals())
            declare(v, v.type() == null ? null : annotation(v.type(), v.position()), v.type() == null, false);
        checkBlock(f.body(), false);  //для тела не надо создавать еще одну область
        for (Variable local : f.locals()) {
            Symbol symbol = scopes.peek().get(local.name());
            if (symbol != null && symbol.inferred() && symbol.type() == null)
                error(local.position(), "Не удалось вывести тип локальной переменной '" + local.name() + "': нет присваивания");
        }
    }

    private void declare(Variable v, Type type, boolean inferred, boolean parameter) {//добавляет переменную в текущую обл видимости
        Map<String, Symbol> scope = scopes.peek();
        if (scope.containsKey(v.name())) { error(v.position(), "Повторное объявление имени '" + v.name() + "'"); return; }
        
        scope.put(v.name(), new Symbol(type, inferred, parameter));
        if (inferred && type != null) currentInferred.put(v.name(), type);
    }

    private void checkBlock(Block block, boolean nested) {
        if (nested) scopes.push(new LinkedHashMap<>());//Если блок вложенный, добавляет в стек пустую область
        for (Statement s : block.statements()) checkStatement(s);
        if (nested) scopes.pop();
    }

    private void checkStatement(Statement s) {
        if (s instanceof Block b) { checkBlock(b, true); return; }
        if (s instanceof Assign a) {
            if (a.targets().size() > 1) {//присваивание неск перменным
                if (!(a.value() instanceof Call call)) return;

                List<Type> argumentTypes = call.arguments().stream().map(this::type).toList();
                Signature sig = functions.get(call.name());
                boolean callValid = false;
                if (sig == null) {
                    error(call.position(), "Вызов неизвестной функции '" + call.name() + "'");
                }
                else {
                    multiResultTypes.put(call, sig.returns());
                    callValid = checkArguments(call, sig, argumentTypes);
                }
                expressionTypes.put(call, callValid ? Type.TUPLE : Type.ERROR);
                boolean resultCountMatches = sig != null && sig.returns().size() == a.targets().size();
                if (sig != null && sig.returns().size() != a.targets().size()) //Проверяет, совпадает ли количество результатов функции с количеством переменных слева от =
                    error(call.position(), "Вызов '" + call.name() + "' возвращает " + sig.returns().size() + " знач., ожидалось " + a.targets().size());
                for (int i = 0; i < a.targets().size(); i++) {//пременные слева от =
                    Type t = callValid && resultCountMatches ? sig.returns().get(i) : Type.ERROR;
                    assign(a.targets().get(i), t, a.position());
                }
            } else assign(a.targets().getFirst(), type(a.value()), a.position());
            return;
        }
        if (s instanceof If i) {
            require(type(i.condition()), Type.BOOL, i.condition().position(), "Условие if должно иметь тип bool");
            checkBlock(i.thenBranch(), true); if (i.elseBranch() != null) checkBlock(i.elseBranch(), true); return;
        }
        if (s instanceof While w) {
            require(type(w.condition()), Type.BOOL, w.condition().position(), "Условие while должно иметь тип bool");
            if (w.invariant() != null) require(type(w.invariant()), Type.BOOL, w.invariant().position(), "Инвариант должен иметь тип bool");
            checkBlock(w.body(), true); return;
        }
        if (s instanceof Assert a) require(type(a.predicate()), Type.BOOL, a.predicate().position(), "assert должен иметь тип bool");
        if (s instanceof Assume a) require(type(a.predicate()), Type.BOOL, a.predicate().position(), "assume должен иметь тип bool");
    }

    private void assign(String name, Type value, funny.lexer.SourcePosition pos) {
        Symbol symbol = lookup(name);
        if (symbol == null) { error(pos, "Неизвестное имя '" + name + "'"); return; }
        if (symbol.parameter()) error(pos, "Нельзя изменять входной параметр '" + name + "'");
        if (symbol.type() == null) {
            Map<String, Symbol> scope = findScope(name);
            if (value != Type.ERROR) { scope.put(name, new Symbol(value, true, false)); currentInferred.put(name, value); }
        } else require(value, symbol.type(), pos, "Несовместимый тип присваивания имени '" + name + "'");
    }

    private Type type(Expression e) {//принимает выражение из аст, вовращает его тип
        Type result;
        if (e instanceof IntegerLiteral) result = Type.INT;
        else if (e instanceof BooleanLiteral) result = Type.BOOL;
        else if (e instanceof Name n) {//имя пременной
            Symbol s = lookup(n.name());
            if (s == null) { error(n.position(), "Использование неизвестного имени '" + n.name() + "'"); result = Type.ERROR; }
            else if (s.type() == null) { error(n.position(), "Тип локальной переменной '" + n.name() + "' ещё не выведен"); result = Type.ERROR; }
            else result = s.type();
        } else if (e instanceof Unary u) {
            Type operand = type(u.operand());
            Type expected = u.operator().equals("not") ? Type.BOOL : Type.INT;
            result = require(operand, expected, u.position(), "Оператор '" + u.operator() + "' требует " + expected)
                    ? expected : Type.ERROR;
        } else if (e instanceof Binary b) result = binary(b);
        else if (e instanceof Call c) result = call(c);
        else if (e instanceof ArrayRead a) {
            Type array = type(a.array()), index = type(a.index());
            boolean arrayValid = require(array, Type.INT_ARRAY, a.array().position(), "Индексация требует массив int[]");
            boolean indexValid = require(index, Type.INT, a.index().position(), "Индекс массива должен иметь тип int");
            result = arrayValid && indexValid ? Type.INT : Type.ERROR;
        } else if (e instanceof ArraySet a) {
            Type array = type(a.array()), index = type(a.index()), value = type(a.value());
            boolean arrayValid = require(array, Type.INT_ARRAY, a.array().position(), "Обновление требует массив int[]");
            boolean indexValid = require(index, Type.INT, a.index().position(), "Индекс массива должен иметь тип int");
            boolean valueValid = require(value, Type.INT, a.value().position(), "Элемент массива должен иметь тип int");
            result = arrayValid && indexValid && valueValid ? Type.INT_ARRAY : Type.ERROR;
        } else result = Type.ERROR;
        expressionTypes.put(e, result); return result;
    }

    private Type binary(Binary b) {
        Type left = type(b.left()), right = type(b.right());
        String op = b.operator();
        switch (op) {
            case "+", "-", "*", "/" -> {
                boolean leftValid = require(left, Type.INT, b.left().position(), "Оператор '" + op + "' требует int");
                boolean rightValid = require(right, Type.INT, b.right().position(), "Оператор '" + op + "' требует int");
                return leftValid && rightValid ? Type.INT : Type.ERROR;
            }
            case "and", "or", "->" -> {
                boolean leftValid = require(left, Type.BOOL, b.left().position(), "Оператор '" + op + "' требует bool");
                boolean rightValid = require(right, Type.BOOL, b.right().position(), "Оператор '" + op + "' требует bool");
                return leftValid && rightValid ? Type.BOOL : Type.ERROR;
            }
            case "<", "<=", ">", ">=" -> {
                boolean leftValid = require(left, Type.INT, b.left().position(), "Сравнение требует int");
                boolean rightValid = require(right, Type.INT, b.right().position(), "Сравнение требует int");
                return leftValid && rightValid ? Type.BOOL : Type.ERROR;
            }
            case "==", "!=" -> {
                if (left == Type.ERROR || right == Type.ERROR) return Type.ERROR;
                if (left != right) {
                    error(b.position(), "Операнды '" + op + "' имеют разные типы: " + left + " и " + right);
                    return Type.ERROR;
                }
                return Type.BOOL;
            }
            default -> { return Type.ERROR; }
        }
    }

    private Type call(Call c) {
        List<Type> args = c.arguments().stream().map(this::type).toList();
        if (c.name().equals("length")) {
            boolean valid = args.size() == 1;
            if (!valid) error(c.position(), "length ожидает 1 аргумент, получено " + args.size());
            if (!args.isEmpty())
                valid &= require(args.getFirst(), Type.INT_ARRAY, c.arguments().getFirst().position(), "Аргумент length должен иметь тип int[]");
            return valid ? Type.INT : Type.ERROR;
        }
        Signature sig = functions.get(c.name());
        if (sig == null) { error(c.position(), "Вызов неизвестной функции '" + c.name() + "'"); return Type.ERROR; }
        boolean valid = checkArguments(c, sig, args);
        if (sig.returns().size() != 1) {
            error(c.position(), "Функция '" + c.name() + "' возвращает " + sig.returns().size() + " значений; в выражении ожидается одно");
            return Type.ERROR;
        }
        if (!valid) return Type.ERROR;
        return sig.returns().getFirst();
    }

    private boolean checkArguments(Call call, Signature signature, List<Type> argumentTypes) {
        boolean valid = argumentTypes.size() == signature.parameters().size();
        if (!valid)
            error(call.position(), "Функция '" + call.name() + "' ожидает " + signature.parameters().size()
                    + " аргументов, получено " + argumentTypes.size());
        for (int i = 0; i < Math.min(argumentTypes.size(), signature.parameters().size()); i++) {
            boolean argumentValid = require(argumentTypes.get(i), signature.parameters().get(i),
                    call.arguments().get(i).position(), "Неверный тип аргумента " + (i + 1)
                            + " функции '" + call.name() + "'");
            valid &= argumentValid;
        }
        for (Type argumentType : argumentTypes) valid &= argumentType != Type.ERROR;
        return valid;
    }

    private Type annotation(String text, funny.lexer.SourcePosition pos) {
        Type t = Type.fromAnnotation(text); if (t == Type.ERROR) error(pos, "Неизвестный тип '"+text+"'"); return t;
    }
    private boolean require(Type actual, Type expected, funny.lexer.SourcePosition pos, String message) {
        if (actual == Type.ERROR) return false;
        if (actual != expected) {
            error(pos, message + ": получен " + actual);
            return false;
        }
        return true;
    }
    private Symbol lookup(String name) { for (Map<String, Symbol> scope : scopes) if (scope.containsKey(name)) return scope.get(name); return null; }
    private Map<String, Symbol> findScope(String name) { for (Map<String, Symbol> scope : scopes) if (scope.containsKey(name)) return scope; throw new IllegalStateException(); }
    private void error(funny.lexer.SourcePosition pos, String message) { diagnostics.add(new SemanticDiagnostic(pos, message)); }
}
