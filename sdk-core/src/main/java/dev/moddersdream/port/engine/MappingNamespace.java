package dev.moddersdream.port.engine;

import java.util.Locale;

public enum MappingNamespace {
    MCP,
    SRG,
    SEARGE,
    YARN,
    INTERMEDIARY,
    MOJANG,
    OBFUSCATED;

    public MappingNamespace canonical() {
        return this == SEARGE ? SRG : this;
    }

    public static MappingNamespace parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Mapping namespace must not be blank");
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "searge" -> SEARGE;
            case "srg" -> SRG;
            case "mcp" -> MCP;
            case "yarn", "named" -> YARN;
            case "intermediary" -> INTERMEDIARY;
            case "mojang", "official" -> MOJANG;
            case "obf", "obfuscated" -> OBFUSCATED;
            default -> throw new IllegalArgumentException("Unsupported mapping namespace: " + value);
        };
    }
}
