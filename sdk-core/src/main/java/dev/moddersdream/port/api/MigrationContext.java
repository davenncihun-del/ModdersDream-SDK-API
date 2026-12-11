package dev.moddersdream.port.api;

import com.github.javaparser.ast.CompilationUnit;

import java.nio.file.Path;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

public interface MigrationContext {
    Path projectRoot();
    String fromVersion();
    String toVersion();
    boolean dryRun();
    boolean excluded(Path path);
    List<Path> javaFiles();
    CompilationUnit compilationUnit(Path file) throws Exception;
    void record(String ruleId, Path file, int line, String summary, double confidence);
    void flag(Path file, int line, String todo, double confidence);
    boolean proposeSourceEdit(Path file, int start, int end, String expected, String replacement,
                              String ruleId, int priority, double confidence) throws IOException;
    void remapJsonFiles(Map<String, String> keyMappings,
                        Map<String, String> pathSegmentMappings,
                        Map<Integer, Integer> packFormatMappings) throws IOException;
    Map<Path, String> proposedChanges();
    Map<Path, byte[]> proposedAssets();
    Set<Path> deletions();
    void delete(Path file);
}
