package dev.moddersdream.port.builtin;

import dev.moddersdream.port.engine.DefaultMigrationContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SemanticBuiltinRulesTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void rewritesUnambiguousItemStackHoverNameAndUnbreakableCallsAndAddsImport() throws Exception {
        Path sourceFile = temporaryDirectory.resolve("ItemHelper.java");
        Files.writeString(sourceFile, """
            package example;

            import net.minecraft.world.item.ItemStack;

            class ItemHelper {
                void rename(ItemStack stack, Object title, Object nonStack) {
                    if (stack.hasCustomHoverName()) {
                        stack.resetHoverName();
                    }
                    stack.setHoverName(title);
                    stack.removeTagKey("Unbreakable");
                    var hand = player.getMainHandItem();
                    hand.resetHoverName();
                    nonStack.resetHoverName();
                }
            }
            """);

        var context = new DefaultMigrationContext(temporaryDirectory, "1.20.4", "1.20.5", true);
        new DataComponentsSemanticRule().apply(context);

        String result = context.proposedChanges().get(sourceFile);
        assertTrue(result.contains("import net.minecraft.core.component.DataComponents;"), result);
        assertTrue(result.contains("stack.has(DataComponents.CUSTOM_NAME)"), result);
        assertTrue(result.contains("stack.remove(DataComponents.CUSTOM_NAME)"), result);
        assertTrue(result.contains("stack.set(DataComponents.CUSTOM_NAME, title)"), result);
        assertTrue(result.contains("stack.remove(DataComponents.UNBREAKABLE)"), result);
        assertTrue(result.contains("hand.remove(DataComponents.CUSTOM_NAME)"), result);
        assertTrue(result.contains("nonStack.resetHoverName();"), result);
    }

    @Test
    void rewritesBlockEntitySaveAdditionalAndLoadOverridesWithHolderLookup() throws Exception {
        Path sourceFile = temporaryDirectory.resolve("ChestBlockEntity.java");
        Files.writeString(sourceFile, """
            package example;

            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.level.block.entity.BlockEntity;

            class ChestBlockEntity extends BlockEntity {
                @Override
                protected void saveAdditional(CompoundTag tag) {
                    super.saveAdditional(tag);
                    tag.putInt("count", 1);
                }

                @Override
                public void load(CompoundTag tag) {
                    super.load(tag);
                }
            }

            class PlainHelper {
                public void load(CompoundTag tag) {}
            }
            """);

        var context = new DefaultMigrationContext(temporaryDirectory, "1.20.4", "1.20.5", true);
        new BlockEntityHolderLookupRule().apply(context);

        String result = context.proposedChanges().get(sourceFile);
        assertTrue(result.contains("import net.minecraft.core.HolderLookup;"), result);
        assertTrue(result.contains("protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries)"), result);
        assertTrue(result.contains("super.saveAdditional(tag, registries);"), result);
        assertTrue(result.contains("public void loadAdditional(CompoundTag tag, HolderLookup.Provider registries)"), result);
        assertTrue(result.contains("super.loadAdditional(tag, registries);"), result);
        assertTrue(result.contains("class PlainHelper {\n    public void load(CompoundTag tag) {}"), result);
        assertFalse(result.contains("super.load(tag);"), result);
    }
}
