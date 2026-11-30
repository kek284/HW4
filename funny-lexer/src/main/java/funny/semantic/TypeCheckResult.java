package funny.semantic;

import funny.parser.Ast;
import funny.parser.Ast.Call;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

public record TypeCheckResult(Ast.Program program/*разобранная программа из парсера */, List<SemanticDiagnostic> diagnostics/*список ошибок */,
                              Map<Ast.Expression, Type> expressionTypes/*тип каждого проверенного выражения*/,
                              Map<String, Map<String, Type>> localTypes/*типы лок перменных сгруппированных по функциям */,
                              Map<Call, List<Type>> multiResultTypes/*типы результатов вызовов возвр несколько значений */) {
    public TypeCheckResult {
        diagnostics = List.copyOf(diagnostics);
        expressionTypes = Collections.unmodifiableMap(new IdentityHashMap<>(expressionTypes));
        localTypes = localTypes.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, e -> Map.copyOf(e.getValue())));//копируются и карта функций и карты перменных внутри нее

        var callTypes = new IdentityHashMap<Call, List<Type>>();//временная карта для типо многорез вызовов
        multiResultTypes.forEach((call, types) -> callTypes.put(call, List.copyOf(types)));
        multiResultTypes = Collections.unmodifiableMap(callTypes);
    }
    public boolean success() { return diagnostics.isEmpty(); }
}
