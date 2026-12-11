package dev.moddersdream.port.api;

public record RuleResult(String ruleId, String file, int line, String summary, double confidence) {
    public RuleResult {
        if (confidence < 0.0 || confidence > 1.0) {
            throw new IllegalArgumentException("Confidence must be between 0 and 1");
        }
    }
}
