package dev.moddersdream.port.template;

import dev.moddersdream.port.api.MigrationContext;
import dev.moddersdream.port.api.PortRule;
import dev.moddersdream.port.api.PortingRule;

@PortRule(from = "1.20.1", to = "1.20.5", id = "nbt-to-data-components-1.20.1",
    description = "Flags ItemStack NBT access for a Data Components migration")
public final class NbtToDataComponentRule1201 implements PortingRule {
    @Override
    public void apply(MigrationContext context) throws Exception {
        new NbtToDataComponentRule().apply(context);
    }
}
