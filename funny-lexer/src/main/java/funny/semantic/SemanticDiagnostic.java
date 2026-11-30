package funny.semantic;

import funny.lexer.SourcePosition;

public record SemanticDiagnostic(SourcePosition position, String message) {
    @Override public String toString() { 
        return position + ": " + message; 
    }
}
