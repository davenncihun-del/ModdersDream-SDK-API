package dev.moddersdream.port.engine;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MigrationGraphTest {
    @Test
    void findsTheShortestMultiEraRoute() {
        MigrationGraph graph = new MigrationGraph()
            .addHop("1.12.2", "1.13.2")
            .addHop("1.13.2", "1.16.5")
            .addHop("1.16.5", "1.17.1")
            .addHop("1.12.2", "1.17.1");

        assertEquals(1, graph.findPath("1.12.2", "1.17.1").size());
        assertEquals("1.17.1", graph.findPath("1.12.2", "1.17.1").get(0).to());
    }

    @Test
    void rejectsUnreachableVersions() {
        MigrationGraph graph = new MigrationGraph().addHop("1.20.4", "1.20.5");
        assertThrows(IllegalArgumentException.class, () -> graph.findPath("1.12.2", "1.21.1"));
    }

    @Test
    void findsTheBuiltInMultiHopEraRoute() {
        MigrationGraph graph = new MigrationGraph()
            .addHop("1.12.2", "1.13.2")
            .addHop("1.13.2", "1.16.5")
            .addHop("1.16.5", "1.17.1")
            .addHop("1.17.1", "1.18.2")
            .addHop("1.18.2", "1.19.2")
            .addHop("1.19.2", "1.19.4")
            .addHop("1.19.4", "1.20.4")
            .addHop("1.20.4", "1.20.5");

        var route = graph.findPath("1.12.2", "1.20.5");
        assertEquals(8, route.size());
        assertEquals("1.20.5", route.get(route.size() - 1).to());
    }

    @Test
    void traversesDowngradeAndNamespaceChangingHops() {
        MigrationGraph graph = new MigrationGraph()
            .addHop("1.12.2", "1.13.2")
            .addHop(
                new MigrationGraph.State("1.16.5", MappingNamespace.MCP),
                new MigrationGraph.State("1.17.1", MappingNamespace.MOJANG))
            .addHop(
                new MigrationGraph.State("1.17.1", MappingNamespace.MOJANG),
                new MigrationGraph.State("1.18.2", MappingNamespace.MOJANG));

        assertEquals("1.12.2", graph.findPath("1.13.2", "1.12.2").get(0).to());
        var namespaceRoute = graph.findPath(
            new MigrationGraph.State("1.16.5", MappingNamespace.MCP),
            new MigrationGraph.State("1.18.2", MappingNamespace.MOJANG));
        assertEquals(2, namespaceRoute.size());
        assertEquals(MappingNamespace.MOJANG, namespaceRoute.get(0).to().namespace());
    }
}
