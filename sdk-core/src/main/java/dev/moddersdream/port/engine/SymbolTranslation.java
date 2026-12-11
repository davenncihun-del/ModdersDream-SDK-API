package dev.moddersdream.port.engine;

public record SymbolTranslation(
    String file,
    int line,
    String fromSymbol,
    String toSymbol,
    String ruleId,
    double confidence
) { }
