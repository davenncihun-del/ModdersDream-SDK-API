package dev.moddersdream.port.engine;

public record ConflictRecord(
    String file,
    int startLine,
    int endLine,
    String incumbentRule,
    String incomingRule,
    String winningRule,
    String retainedEdit,
    String rejectedEdit
) { }
