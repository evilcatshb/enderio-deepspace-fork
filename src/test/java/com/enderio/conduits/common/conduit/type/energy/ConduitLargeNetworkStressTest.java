package com.enderio.conduits.common.conduit.type.energy;

import com.enderio.conduits.common.network.ConduitSavedData;
import com.enderio.conduits.common.conduit.ConduitGraphObject;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import dev.gigaherz.graph3.Graph;
import dev.gigaherz.graph3.GraphObject;
import dev.gigaherz.graph3.Mergeable;
import net.minecraftforge.energy.IEnergyStorage;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Executable stress checks for the standard conduit graph loader and energy scheduler. */
public final class ConduitLargeNetworkStressTest {
    private static final int NODE_COUNT = 16_384;

    public static void main(String[] args) {
        testUnionBySizeRestoration();
        testLinearNbtSerialization();
        testBoundedFairEnergyDistribution();
        testKubejsMixinCompatibilityHook();
        System.out.println("PASS: " + NODE_COUNT + "-node GraphLib restoration, linear NBT serialization and bounded/fair energy scheduling.");
    }

    private static void testUnionBySizeRestoration() {
        List<TestNode> nodes = new ArrayList<>(NODE_COUNT);
        for (int i = 0; i < NODE_COUNT; i++) nodes.add(new TestNode());
        Graph.integrate(nodes.get(0), List.of());

        // Build a large component at high indices, then connect many lower-index
        // singleton components to it. This is the adversarial ordering that caused
        // GraphLib3 to copy the large component repeatedly without union-by-size.
        for (int i = 101; i < NODE_COUNT; i++) {
            ConduitSavedData.connectBySize(nodes.get(i - 1), nodes.get(i));
        }
        TestNode hub = nodes.get(NODE_COUNT / 2);
        for (int i = 0; i < 100; i++) {
            ConduitSavedData.connectBySize(nodes.get(i), hub);
        }

        Graph<Mergeable.Dummy> graph = nodes.get(0).getGraph();
        if (graph == null || graph.getObjects().size() != NODE_COUNT) {
            throw new AssertionError("Restored component did not contain every node");
        }
        for (TestNode node : nodes) {
            if (node.getGraph() != graph) throw new AssertionError("Node escaped the restored component");
        }
        long assignments = nodes.stream().mapToLong(node -> node.graphAssignments).sum();
        if (assignments > NODE_COUNT * 3L) {
            throw new AssertionError("Graph restoration copied too many node references: " + assignments);
        }
    }

    private static void testLinearNbtSerialization() {
        final int count = 8193;
        List<ConduitGraphObject<EnergyConduitData>> nodes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            nodes.add(new ConduitGraphObject<>(new BlockPos(i, 64, 0), new EnergyConduitData()));
        }
        Graph.integrate(nodes.get(0), List.of());
        for (int i = 1; i < count; i++) ConduitSavedData.connectBySize(nodes.get(i - 1), nodes.get(i));
        try {
            var serializer = ConduitSavedData.class.getDeclaredMethod("serializeGraph", Graph.class);
            serializer.setAccessible(true);
            CompoundTag serialized = (CompoundTag) serializer.invoke(null, nodes.get(0).getGraph());
            ListTag objects = serialized.getList("GraphObjects", 10);
            ListTag edges = serialized.getList("GraphConnections", 10);
            if (objects.size() != count || edges.size() != count - 1) {
                throw new AssertionError("Conduit NBT graph shape changed: " + objects.size() + " nodes, " + edges.size() + " edges");
            }
            CompoundTag first = objects.getCompound(0);
            if (!first.contains("BlockPos") || !first.contains("Data")) throw new AssertionError("Legacy node NBT fields missing");
            CompoundTag energy = first.getCompound("Data");
            if (!energy.contains("MaxEnergyStored") || !energy.contains("EnergyStored")) {
                throw new AssertionError("Legacy energy NBT fields missing");
            }
            CompoundTag firstEdge = edges.getCompound(0);
            if (!firstEdge.contains("0") || !firstEdge.contains("1")) throw new AssertionError("Legacy edge index fields missing");
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Could not invoke conduit graph serializer", e);
        }
    }

    private static void testKubejsMixinCompatibilityHook() {
        try {
            var method = EnergyConduitTicker.class.getDeclaredMethod(
                "extractEnergy", IEnergyStorage.class, List.class, int.class, Consumer.class);
            if (!java.lang.reflect.Modifier.isPrivate(method.getModifiers()) || method.getReturnType() != void.class) {
                throw new AssertionError("KubeJS-EnderIO compatibility hook has the wrong visibility or return type");
            }
        } catch (NoSuchMethodException e) {
            throw new AssertionError("KubeJS-EnderIO 0.6.0 Mixin target method/descriptor is missing", e);
        }
    }

    private static void testBoundedFairEnergyDistribution() {
        TestEnergyStorage source = new TestEnergyStorage(64, 64);
        List<IEnergyStorage> sinks = new ArrayList<>();
        List<TestEnergyStorage> concreteSinks = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            TestEnergyStorage sink = new TestEnergyStorage(0, 1);
            sinks.add(sink);
            concreteSinks.add(sink);
        }

        int cursor = 0;
        long totalBefore = source.getEnergyStored();
        for (int tick = 0; tick < 4; tick++) {
            cursor = EnergyConduitTicker.transferEnergyBounded(source, sinks, cursor);
            long total = source.getEnergyStored();
            for (TestEnergyStorage sink : concreteSinks) total += sink.getEnergyStored();
            if (total != totalBefore) throw new AssertionError("Energy was lost or duplicated");
            if (tick < 3 && cursor != ((tick + 1) * 16) % 64) {
                throw new AssertionError("Sink cursor did not advance fairly");
            }
        }
        if (source.getEnergyStored() != 0) throw new AssertionError("Source was not drained after four bounded passes");
        for (TestEnergyStorage sink : concreteSinks) {
            if (sink.getEnergyStored() != 1) throw new AssertionError("A sink was starved by cursor scheduling");
        }
    }

    private static final class TestNode implements GraphObject<Mergeable.Dummy> {
        private Graph<Mergeable.Dummy> graph;
        private long graphAssignments;
        @Override public Graph<Mergeable.Dummy> getGraph() { return graph; }
        @Override public void setGraph(Graph<Mergeable.Dummy> graph) { this.graph = graph; graphAssignments++; }
    }

    private static final class TestEnergyStorage implements IEnergyStorage {
        private int stored;
        private final int capacity;
        private TestEnergyStorage(int stored, int capacity) { this.stored = stored; this.capacity = capacity; }
        @Override public int receiveEnergy(int maxReceive, boolean simulate) {
            int accepted = Math.min(Math.max(0, maxReceive), capacity - stored);
            if (!simulate) stored += accepted;
            return accepted;
        }
        @Override public int extractEnergy(int maxExtract, boolean simulate) {
            int extracted = Math.min(Math.max(0, maxExtract), stored);
            if (!simulate) stored -= extracted;
            return extracted;
        }
        @Override public int getEnergyStored() { return stored; }
        @Override public int getMaxEnergyStored() { return capacity; }
        @Override public boolean canExtract() { return true; }
        @Override public boolean canReceive() { return true; }
    }
}



