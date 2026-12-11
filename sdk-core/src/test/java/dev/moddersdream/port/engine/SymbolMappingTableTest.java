package dev.moddersdream.port.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SymbolMappingTableTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void recognizesLegacySeargeAndModernMappingNamespaces() {
        assertEquals(MappingNamespace.SEARGE, MappingNamespace.parse("searge"));
        assertEquals(MappingNamespace.SRG, MappingNamespace.parse("srg").canonical());
        assertEquals(MappingNamespace.YARN, MappingNamespace.parse("named"));
        assertEquals(MappingNamespace.MOJANG, MappingNamespace.parse("official"));
    }

    @Test
    void resolvesClassMethodFieldAndPackageMappingsInBothDirections() {
        var methodFrom = new SymbolMappingTable.MethodSymbol(
            "net/minecraft/entity/player/PlayerEntity", "getName", "()Ljava/lang/String;");
        var methodTo = new SymbolMappingTable.MethodSymbol(
            "net/minecraft/world/entity/player/Player", "getName", "()Ljava/lang/String;");
        var fieldFrom = new SymbolMappingTable.FieldSymbol(
            "net/minecraft/block/Blocks", "WOOL", "Lnet/minecraft/block/Block;");
        var fieldTo = new SymbolMappingTable.FieldSymbol(
            "net/minecraft/world/level/block/Blocks", "WHITE_WOOL",
            "Lnet/minecraft/world/level/block/Block;");
        SymbolMappingTable table = SymbolMappingTable.builder(
                MappingNamespace.YARN, MappingNamespace.MOJANG)
            .addClassMapping("net/minecraft/util/math/BlockPos", "net/minecraft/core/BlockPos")
            .addPackageMapping("net/minecraft/block", "net/minecraft/world/level/block")
            .addMethodMapping(methodFrom, methodTo)
            .addFieldMapping(fieldFrom, fieldTo)
            .build();

        assertEquals("net.minecraft.core.BlockPos", table.mapClass(
            "net.minecraft.util.math.BlockPos", MappingNamespace.YARN, MappingNamespace.MOJANG)
            .orElseThrow());
        assertEquals("net.minecraft.util.math.BlockPos", table.mapClass(
            "net.minecraft.core.BlockPos", MappingNamespace.MOJANG, MappingNamespace.YARN)
            .orElseThrow());
        assertEquals("net.minecraft.world.level.block.state.BlockState", table.mapClass(
            "net.minecraft.block.state.BlockState", MappingNamespace.YARN, MappingNamespace.MOJANG)
            .orElseThrow());
        assertEquals("net.minecraft.block.state", table.mapPackage(
            "net.minecraft.world.level.block.state", MappingNamespace.MOJANG, MappingNamespace.YARN)
            .orElseThrow());
        assertEquals(methodTo, table.mapMethod(methodFrom,
            MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow());
        assertEquals(methodFrom, table.mapMethod(methodTo,
            MappingNamespace.MOJANG, MappingNamespace.YARN).orElseThrow());
        assertEquals(fieldTo, table.mapField(fieldFrom,
            MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow());
        assertEquals(fieldFrom, table.mapField(fieldTo,
            MappingNamespace.MOJANG, MappingNamespace.YARN).orElseThrow());
    }

    @Test
    void loadsCompactYamlWithOwnedMethodAndFieldDescriptors() throws Exception {
        Path mappingFile = temporaryDirectory.resolve("symbols.yml");
        Files.writeString(mappingFile, """
            sourceNamespace: YARN
            targetNamespace: MOJANG
            classes:
              net/minecraft/util/math/BlockPos: net/minecraft/core/BlockPos
            methods:
              - from:
                  owner: net/minecraft/util/math/BlockPos
                  name: getX
                  descriptor: ()I
                to:
                  owner: net/minecraft/core/BlockPos
                  name: getX
                  descriptor: ()I
            fields:
              - from:
                  owner: net/minecraft/block/Blocks
                  name: WOOL
                  descriptor: Lnet/minecraft/block/Block;
                to:
                  owner: net/minecraft/world/level/block/Blocks
                  name: WHITE_WOOL
                  descriptor: Lnet/minecraft/world/level/block/Block;
            packages:
              net/minecraft/block: net/minecraft/world/level/block
            """);

        SymbolMappingTable table = SymbolMappingTable.load(mappingFile);
        assertEquals("net/minecraft/core/BlockPos", table.mapClass(
            "net/minecraft/util/math/BlockPos", MappingNamespace.YARN, MappingNamespace.MOJANG)
            .orElseThrow());
        assertEquals("getX", table.mapMethod(new SymbolMappingTable.MethodSymbol(
            "net/minecraft/util/math/BlockPos", "getX", "()I"),
            MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow().name());
        assertEquals("WHITE_WOOL", table.mapField(new SymbolMappingTable.FieldSymbol(
            "net/minecraft/block/Blocks", "WOOL", "Lnet/minecraft/block/Block;"),
            MappingNamespace.YARN, MappingNamespace.MOJANG).orElseThrow().name());
    }

    @Test
    void loadsTinyAndTsrgNamespaceTables() throws Exception {
        Path tinyFile = temporaryDirectory.resolve("symbols.tiny");
        Files.writeString(tinyFile, """
            tiny\t2\t0\tintermediary\tnamed
            c\tnet/minecraft/class_2338\tnet/minecraft/util/math/BlockPos
            \tm\t(I)V\tmethod_10161\tgetX
            """);
        SymbolMappingTable tiny = SymbolMappingTable.load(tinyFile);
        assertEquals("net/minecraft/util/math/BlockPos", tiny.mapClass(
            "net/minecraft/class_2338", MappingNamespace.INTERMEDIARY, MappingNamespace.YARN)
            .orElseThrow());
        assertEquals("getX", tiny.mapMethod(new SymbolMappingTable.MethodSymbol(
            "net/minecraft/class_2338", "method_10161", "(I)V"),
            MappingNamespace.INTERMEDIARY, MappingNamespace.YARN).orElseThrow().name());

        Path tsrgFile = temporaryDirectory.resolve("symbols.tsrg");
        Files.writeString(tsrgFile, """
            tsrg2 obf srg
            a net/minecraft/Block
            \tb (I)V func_1
            \tc I field_1
            """);
        SymbolMappingTable tsrg = SymbolMappingTable.load(tsrgFile);
        assertEquals("net/minecraft/Block", tsrg.mapClass(
            "a", MappingNamespace.OBFUSCATED, MappingNamespace.SRG).orElseThrow());
        assertEquals("func_1", tsrg.mapMethod(new SymbolMappingTable.MethodSymbol(
            "a", "b", "(I)V"), MappingNamespace.OBFUSCATED, MappingNamespace.SRG)
            .orElseThrow().name());
        assertTrue(tsrg.mapField(new SymbolMappingTable.FieldSymbol(
            "a", "c", "I"), MappingNamespace.OBFUSCATED, MappingNamespace.SRG).isPresent());
    }
}
