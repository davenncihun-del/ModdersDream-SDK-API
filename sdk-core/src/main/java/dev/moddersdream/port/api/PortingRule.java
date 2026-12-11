package dev.moddersdream.port.api;

public interface PortingRule {
    void apply(MigrationContext context) throws Exception;
}
