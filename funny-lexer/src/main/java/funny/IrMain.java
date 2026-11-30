package funny;

import funny.dfa.DfaBuilder;
import funny.dfa.DfaMinimizer;
import funny.ir.BasicBlock;
import funny.ir.ControlFlowGraph;
import funny.ir.InterferenceGraph;
import funny.ir.IrFunction;
import funny.ir.IrGenerator;
import funny.ir.IrOptimizer;
import funny.ir.IrPrinter;
import funny.ir.IrProgram;
import funny.ir.Liveness;
import funny.ir.Ir.Temporary;
import funny.lexer.Lexer;
import funny.lexer.LexerException;
import funny.lexer.SourcePosition;
import funny.nfa.NfaBuilder;
import funny.parser.Parser;
import funny.semantic.TypeCheckResult;
import funny.semantic.TypeChecker;
import funny.token.TokenSpecs;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public final class IrMain {
    private IrMain() {}

    private record Config(Path source, boolean constants, boolean algebraic, boolean dce, Path cfgDot, Path interferenceDot, boolean help) {}

    public static void main(String[] args) { System.exit(run(args)); }

    public static int run(String[] args) {
        try {
            Config config = parseArgs(args);

            if (config.help()) { usage(); return 0; }

            String source = config.source() == null
                    ? Files.readString(Path.of("examples/full.funny"), StandardCharsets.UTF_8)
                    : config.source().toString().equals("-")
                    ? new String(System.in.readAllBytes(), StandardCharsets.UTF_8)
                    : Files.readString(config.source(), StandardCharsets.UTF_8);

            var nfa = new NfaBuilder().buildAll(TokenSpecs.create());
            var dfa = new DfaMinimizer().minimize(new DfaBuilder().build(nfa));
            var parsed = new Parser(new Lexer(dfa).tokenize(source), SourcePosition.endOf(source)).parse();

            parsed.diagnostics().forEach(System.err::println);
            if (!parsed.success()) return 1;

            TypeCheckResult checked = new TypeChecker().check(parsed.program());

            checked.diagnostics().forEach(System.err::println);
            if (!checked.success()) return 1;

            IrProgram before = new IrGenerator().generate(checked);
            IrProgram after = new IrOptimizer().optimize(before,
                    new IrOptimizer.Options(config.constants(), config.algebraic(), config.dce()));

            System.out.println("=== IR до оптимизаций ===");
            System.out.print(IrPrinter.print(before));
            System.out.println("=== IR после оптимизаций ===");
            System.out.print(IrPrinter.print(after));
            printMetrics(before, after);

            if (config.cfgDot() != null) Files.writeString(config.cfgDot(), cfgDot(after), StandardCharsets.UTF_8);
            if (config.interferenceDot() != null) Files.writeString(config.interferenceDot(), interferenceDot(after), StandardCharsets.UTF_8);

            return 0;
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage()); usage(); return 2;
        } catch (LexerException e) {
            System.err.println(e.getMessage()); return 1;
        } catch (IOException e) {
            System.err.println("Ошибка ввода/вывода: " + e.getMessage()); return 2;
        }
    }

    private static Config parseArgs(String[] args) {
        Path source = null, cfgDot = null, interferenceDot = null;
        boolean constants = true, algebraic = true, dce = true, help = false;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--help") || arg.equals("-h")) help = true;
            else if (arg.equals("--no-const-prop")) constants = false;
            else if (arg.equals("--no-algebraic")) algebraic = false;
            else if (arg.equals("--no-dce")) dce = false;
            else if (arg.equals("--cfg-dot")) cfgDot = Path.of(requireValue(args, ++i, arg));
            else if (arg.startsWith("--cfg-dot=")) cfgDot = Path.of(arg.substring("--cfg-dot=".length()));
            else if (arg.equals("--interference-dot")) interferenceDot = Path.of(requireValue(args, ++i, arg));
            else if (arg.startsWith("--interference-dot=")) interferenceDot = Path.of(arg.substring("--interference-dot=".length()));
            else if (arg.startsWith("-" ) && !arg.equals("-")) throw new IllegalArgumentException("Неизвестный флаг: " + arg);
            else if (source == null) source = Path.of(arg);
            else throw new IllegalArgumentException("Можно указать только один входной файл");
        }
        return new Config(source, constants, algebraic, dce, cfgDot, interferenceDot, help);
    }

    private static String requireValue(String[] args, int index, String option) {
        if (index >= args.length) throw new IllegalArgumentException("Для флага " + option + " нужен путь");
        return args[index];
    }

    private static void printMetrics(IrProgram before, IrProgram after) {
        System.out.println("=== Метрики и раскраска ===");

        for (int i = 0; i < after.functions().size(); i++) {
            IrFunction original = before.functions().get(i), optimized = after.functions().get(i);
            ControlFlowGraph cfg = ControlFlowGraph.build(optimized);
            InterferenceGraph graph = Liveness.interference(cfg);
            Map<Temporary, Integer> colors = graph.greedyColor();
            System.out.printf("%s: инструкции %d -> %d; временные %d -> %d; конфликтов %d; цветов %d%n",
                    optimized.name(), IrPrinter.instructionCount(original), IrPrinter.instructionCount(optimized),
                    IrPrinter.temporaryCount(original), IrPrinter.temporaryCount(optimized), graph.edgeCount(), graph.colorCount());

            System.out.println("  раскраска: " + colors.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey(java.util.Comparator.comparingInt(Temporary::id)))
                    .map(e -> e.getKey() + "=r" + e.getValue()).toList());
        }
    }

    private static String cfgDot(IrProgram program) {
        var out = new StringBuilder("digraph CFG {\n  node [shape=box];\n");

        for (int f = 0; f < program.functions().size(); f++) {
            ControlFlowGraph cfg = ControlFlowGraph.build(program.functions().get(f));
            for (BasicBlock block : cfg.blocks()) {
                String label = program.functions().get(f).name() + "\\l" + block.label() + "\\l"
                        + String.join("\\l", block.instructions().stream().map(Object::toString).toList()) + "\\l";
                out.append("  f").append(f).append("b").append(block.index()).append(" [label=\"")
                        .append(dotEscape(label)).append("\"];\n");
            }

            for (BasicBlock block : cfg.blocks()) for (int successor : block.successors())
                out.append("  f").append(f).append("b").append(block.index()).append(" -> f")
                        .append(f).append("b").append(successor).append(";\n");
        }
        return out.append("}\n").toString();
    }

    private static String interferenceDot(IrProgram program) {
        var out = new StringBuilder("graph Interference {\n");

        for (int f = 0; f < program.functions().size(); f++) {
            IrFunction function = program.functions().get(f);
            int functionIndex = f;
            InterferenceGraph graph = Liveness.interference(ControlFlowGraph.build(function));
            Map<Temporary, Integer> colors = graph.greedyColor();

            graph.edges().forEach((node, neighbours) -> {
                String id = "f" + functionIndex + "t" + node.id();
                out.append("  ").append(id).append(" [label=\"").append(function.name()).append(": ")
                        .append(node).append(" / r").append(colors.get(node)).append("\"];\n");

                for (Temporary neighbour : neighbours) if (node.id() < neighbour.id())
                    out.append("  ").append(id).append(" -- f").append(functionIndex).append("t").append(neighbour.id()).append(";\n");
            });
        }
        return out.append("}\n").toString();
    }

    private static String dotEscape(String value) { return value.replace("\"", "\\\""); }
    private static void usage() {
        System.err.println("Использование: java -cp target/classes funny.IrMain [file.funny|-] [--no-const-prop] [--no-algebraic] [--no-dce] [--cfg-dot path] [--interference-dot path]");
    }
}
