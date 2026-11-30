package funny;

import funny.dfa.DfaBuilder;
import funny.dfa.DfaMinimizer;
import funny.lexer.Lexer;
import funny.lexer.SourcePosition;
import funny.nfa.NfaBuilder;
import funny.parser.Parser;
import funny.semantic.TypeChecker;
import funny.token.TokenSpecs;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TypeCheckerTest {
    private funny.semantic.TypeCheckResult check(String text) {
        var dfa = new DfaMinimizer().minimize(new DfaBuilder().build(new NfaBuilder().buildAll(TokenSpecs.create())));
        var parsed = new Parser(new Lexer(dfa).tokenize(text), SourcePosition.endOf(text)).parse();
        assertTrue(parsed.success(), parsed.diagnostics().toString());
        return new TypeChecker().check(parsed.program());
    }

    @Test void acceptsAndInfersTypes() {
        var result = check("function inc(x:int) returns y:int uses a { a = x + 1; y = a; }");
        assertTrue(result.success(), result.diagnostics().toString());
        assertEquals("int", result.localTypes().get("inc").get("a").toString());
        assertFalse(result.expressionTypes().isEmpty());
    }

    @Test void reportsNamesTypesAndArityWithPositions() {
        var result = check("function f(x:int) returns y:int { y = missing + true; }");
        assertFalse(result.success());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("неизвестного имени 'missing'") && d.position().line() == 1));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("требует int")));
    }

    @Test void checksFunctionSignatureAndMultipleResults() {
        var result = check("function pair(a:int) returns x:int, z:int { x = a; z = a; } function use() returns r:int uses x { x = pair(); r = x; }");
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("ожидает 1 аргументов")));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("возвращает 2 значений")));
    }

    @Test void infersBoolAndArrayLocals() {
        var boolResult = check("function flags() returns r:int uses flag { flag = true; assert flag; r = 1; }");
        assertTrue(boolResult.success(), boolResult.diagnostics().toString());
        assertEquals("bool", boolResult.localTypes().get("flags").get("flag").toString());

        var arrayResult = check("function arrays(a:int[]) returns r:int uses copy { copy = a; r = length(copy); }");
        assertTrue(arrayResult.success(), arrayResult.diagnostics().toString());
        assertEquals("int[]", arrayResult.localTypes().get("arrays").get("copy").toString());
    }

    @Test void rejectsConflictingAssignmentAfterInference() {
        var result = check("function f() returns r:int uses value { value = 1; value = true; r = value; }");
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("Несовместимый тип присваивания имени 'value'")));
        assertEquals("int", result.localTypes().get("f").get("value").toString());
    }

    @Test void reportsReadBeforeInferenceAndNeverInferredLocal() {
        var before = check("function f() returns r:int uses value { assert value; value = true; r = 0; }");
        assertTrue(before.diagnostics().stream().anyMatch(d -> d.message().contains("ещё не выведен")));

        var never = check("function g() returns r:int uses missing { r = 0; }");
        assertTrue(never.diagnostics().stream().anyMatch(d -> d.message().contains("Не удалось вывести тип локальной переменной 'missing'")));
    }

    @Test void badFirstAssignmentDoesNotPreventLaterValidInference() {
        var result = check("function f() returns r:int uses value { value = unknown; value = 3; r = value; }");
        assertFalse(result.success()); // неизвестное имя остаётся диагностикой
        assertEquals("int", result.localTypes().get("f").get("value").toString());
    }

    @Test void infersFromFunctionReturnAndAnnotatesMultiResultCalls() {
        var single = check("function source() returns n:int { n = 7; } function use() returns r:int uses value { value = source(); r = value; }");
        assertTrue(single.success(), single.diagnostics().toString());
        assertEquals("int", single.localTypes().get("use").get("value").toString());

        var pair = check("function pair() returns a:int, b:int { a = 1; b = 2; } function usePair() returns r:int uses x,y { x,y = pair(); r = x + y; }");
        assertTrue(pair.success(), pair.diagnostics().toString());
        assertEquals(1, pair.multiResultTypes().size());
        assertEquals(2, pair.multiResultTypes().values().iterator().next().size());
        assertTrue(pair.expressionTypes().values().stream().anyMatch(t -> t.toString().equals("tuple")));
    }

    @Test void contractsSeeOnlyDeclarationsAvailableAtTheirPosition() {
        var requiresReturn = check("function f(x:int) requires r > 0 returns r:int { r = x; }");
        assertTrue(requiresReturn.diagnostics().stream().anyMatch(d -> d.message().contains("неизвестного имени 'r'")));

        var requiresLocal = check("function g(x:int) requires local > 0 returns r:int uses local { local = 1; r = x; }");
        assertTrue(requiresLocal.diagnostics().stream().anyMatch(d -> d.message().contains("неизвестного имени 'local'")));

        var ensuresLocal = check("function h(x:int) returns r:int ensures local > 0 uses local { local = 1; r = x; }");
        assertTrue(ensuresLocal.diagnostics().stream().anyMatch(d -> d.message().contains("неизвестного имени 'local'")));

        var valid = check("function valid(x:int) requires x > 0 returns r:int ensures r >= x uses local { local = x; r = local; }");
        assertTrue(valid.success(), valid.diagnostics().toString());
    }

    @Test void rejectsParameterMutationByScalarArrayAndTupleAssignment() {
        var result = check("function pair() returns a:int, b:int { a = 1; b = 2; } "
                + "function scalar(x:int) returns r:int { x = 1; r = x; } "
                + "function array(items:int[]) returns r:int { items[0] = 1; r = 0; } "
                + "function tuple(p:int) returns r:int uses temp { p,temp = pair(); r = temp; }");

        assertEquals(3, result.diagnostics().stream()
                .filter(d -> d.message().contains("Нельзя изменять входной параметр"))
                .count());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("входной параметр 'x'")));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("входной параметр 'items'")));
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.message().contains("входной параметр 'p'")));
    }

    @Test void checksTupleCallArgumentsEvenForUnknownFunctionOrWrongArity() {
        var unknown = check("function f() returns r:int uses x,y { x,y = absent(missing, true); r = 0; }");
        assertTrue(unknown.diagnostics().stream().anyMatch(d -> d.message().contains("Вызов неизвестной функции 'absent'")));
        assertTrue(unknown.diagnostics().stream().anyMatch(d -> d.message().contains("неизвестного имени 'missing'")));
        assertTrue(unknown.expressionTypes().entrySet().stream()
                .anyMatch(e -> e.getKey() instanceof funny.parser.Ast.BooleanLiteral && e.getValue() == funny.semantic.Type.BOOL));

        var wrongArity = check("function pair(a:int) returns x:int, y:int { x = a; y = a; } "
                + "function g() returns r:int uses x,y { x,y = pair(missing, true); r = 0; }");
        assertTrue(wrongArity.diagnostics().stream().anyMatch(d -> d.message().contains("ожидает 1 аргументов, получено 2")));
        assertTrue(wrongArity.diagnostics().stream().anyMatch(d -> d.message().contains("неизвестного имени 'missing'")));
        assertTrue(wrongArity.expressionTypes().entrySet().stream()
                .anyMatch(e -> e.getKey() instanceof funny.parser.Ast.BooleanLiteral && e.getValue() == funny.semantic.Type.BOOL));
    }

    @Test void invalidExpressionsDoNotFixInferredLocalType() {
        var invalidArithmetic = check("function f(a:int[]) returns r:int uses x { x = a + 1; x = a; r = length(x); }");
        assertEquals("int[]", invalidArithmetic.localTypes().get("f").get("x").toString());
        assertFalse(invalidArithmetic.diagnostics().stream()
                .anyMatch(d -> d.message().contains("Несовместимый тип присваивания имени 'x'")));

        var invalidCall = check("function source(a:int[]) returns n:int { n = 1; } "
                + "function use() returns r:int uses x { x = source(true); x = 2; r = x; }");
        assertEquals("int", invalidCall.localTypes().get("use").get("x").toString());
        assertTrue(invalidCall.diagnostics().stream().anyMatch(d -> d.message().contains("Неверный тип аргумента 1")));
        assertFalse(invalidCall.diagnostics().stream()
                .anyMatch(d -> d.message().contains("Несовместимый тип присваивания имени 'x'")));
    }
}
