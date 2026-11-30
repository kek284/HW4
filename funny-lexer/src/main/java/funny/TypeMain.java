package funny;

import funny.dfa.DfaBuilder;
import funny.dfa.DfaMinimizer;
import funny.lexer.Lexer;
import funny.lexer.LexerException;
import funny.lexer.SourcePosition;
import funny.nfa.NfaBuilder;
import funny.parser.AstPrinter;
import funny.parser.Parser;
import funny.semantic.TypeCheckResult;
import funny.semantic.TypeChecker;
import funny.token.TokenSpecs;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class TypeMain {
    private TypeMain() {}
    public static void main(String[] args) { System.exit(run(args)); }
    public static int run(String[] args) {
        if (args.length > 1) { System.err.println("Использование: java -cp target/classes funny.TypeMain [file.funny | -]"); return 2; }
        try {
            String source = args.length == 0 ? Files.readString(Path.of("examples/full.funny"), StandardCharsets.UTF_8)
                    : args[0].equals("-") ? new String(System.in.readAllBytes(), StandardCharsets.UTF_8)
                    : Files.readString(Path.of(args[0]), StandardCharsets.UTF_8);
            
            var dfa = new DfaMinimizer().minimize(new DfaBuilder().build(new NfaBuilder().buildAll(TokenSpecs.create())));
            var parsed = new Parser(new Lexer(dfa).tokenize(source), SourcePosition.endOf(source)).parse();
            
            parsed.diagnostics().forEach(System.err::println);
            
            if (!parsed.success()) return 1;
            TypeCheckResult checked = new TypeChecker().check(parsed.program());
            System.out.println(annotatedJson(checked));
            checked.diagnostics().forEach(System.err::println);
            return checked.success() ? 0 : 1;
        } catch (LexerException e) { System.err.println(e.getMessage()); return 1; }
        catch (IOException | java.nio.file.InvalidPathException e) { System.err.println("Ошибка чтения: " + e.getMessage()); return 2; }
    }

    private static String annotatedJson(TypeCheckResult result) {
        var out = new StringBuilder("{\n  \"ast\": ").append(AstPrinter.toJson(result.program()));
        out.append(",\n  \"expressionTypes\": [");
        
        boolean first = true;
        for (var entry : result.expressionTypes().entrySet()) {
            if (!first) out.append(','); first = false;
            
            var e = entry.getKey();
            out.append("\n    {\"kind\":\"").append(e.getClass().getSimpleName()).append("\",\"position\":\"")
                    .append(e.position()).append("\",\"type\":\"").append(entry.getValue()).append('"');
            if (e instanceof funny.parser.Ast.Call call && result.multiResultTypes().containsKey(call)) {
                out.append(",\"resultTypes\":[\"")
                        .append(String.join("\",\"", result.multiResultTypes().get(call).stream().map(Object::toString).toList()))
                        .append("\"]");
            }
            out.append('}');
        }
        if (!first) out.append('\n').append("  ");
        return out.append("],\n  \"localTypes\": ").append(mapJson(result.localTypes())).append("\n}\n").toString();
    }
    private static String mapJson(java.util.Map<String, java.util.Map<String, funny.semantic.Type>> maps) {
        var out = new StringBuilder("{"); boolean f = true;
        
        for (var fn : maps.entrySet()) { if (!f) out.append(','); f = false; out.append("\n    \"").append(fn.getKey()).append("\": {"); boolean g = true;
            for (var v : fn.getValue().entrySet()) { if (!g) out.append(','); g = false; out.append("\"").append(v.getKey()).append("\":\"").append(v.getValue()).append("\""); }
            out.append('}'); }
        if (!f) out.append("\n  "); return out.append('}').toString();
    }
}
