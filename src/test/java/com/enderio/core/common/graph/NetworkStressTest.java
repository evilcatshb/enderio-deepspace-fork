package com.enderio.core.common.graph;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/** Executable stress tests for the generic graph layer; run with graphStressTest. */
public final class NetworkStressTest {
    private static final int NODE_COUNT = 8193;

    public static void main(String[] args) {
        TestNode first = new TestNode(0);
        TestNetwork network = first.getNetwork();
        TestNode previous = first;
        for (int i = 1; i < NODE_COUNT; i++) {
            TestNode next = new TestNode(i);
            // Deliberately call connect from the singleton side to prove receiver reversal.
            network = next.getNetwork().connect(next, previous);
            if (next.getNetwork() != network) throw new AssertionError("Merge receiver mismatch at " + i);
            previous = next;
        }
        if (network.nodeCount() != NODE_COUNT) throw new AssertionError("Unexpected node count");
        if (network.edges().size() != NODE_COUNT - 1) throw new AssertionError("Unexpected edge count");
        if (network.copiedNodes != NODE_COUNT - 1) throw new AssertionError("Merge copied more than the singleton nodes: " + network.copiedNodes);

        // Repeated connects must not create duplicate graph edges.
        for (int i = 0; i < 100; i++) {
            network.connect(first, previous);
            if (network.edges().size() != NODE_COUNT) throw new AssertionError("Duplicate edge inserted");
            network.disconnect(first, previous);
            if (network.edges().size() != NODE_COUNT - 1) throw new AssertionError("Repeated disconnect did not remove the edge");
        }
        // Repeated disconnect is explicitly idempotent.
        network.disconnect(first, previous);

        // Split the long chain at its midpoint.
        network.disconnect(network.nodeAt(NODE_COUNT / 2), network.nodeAt(NODE_COUNT / 2 + 1));
        if (network.nodeCount() + network.createdNodeCount != NODE_COUNT) throw new AssertionError("Split lost or duplicated nodes");
        if (network.createdNetworkCount != 1) throw new AssertionError("Expected exactly one split network");
        System.gc();
        long usedHeap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        System.out.println("PASS: " + NODE_COUNT + " nodes (>4096), " + (NODE_COUNT - 1)
                + " singleton merges, " + network.copiedNodes + " copied nodes, and split topology; post-GC heap="
                + (usedHeap / (1024 * 1024)) + " MiB.");
    }

    private static final class TestNode implements INetworkNode<TestNetwork, TestNode> {
        private final int id;
        @Nullable private TestNetwork network;
        private TestNode(int id) { this.id = id; this.network = new TestNetwork(this); }
        @Override public boolean isValid() { return network != null && network.isValid(); }
        @Override public TestNetwork getNetwork() { if (network == null) throw new IllegalStateException("orphan"); return network; }
        @Override public void setNetwork(@Nullable TestNetwork network) { this.network = network; }
        @Override public String toString() { return "node-" + id; }
    }

    private static final class TestNetwork extends Network<TestNetwork, TestNode> {
        private int copiedNodes;
        private int createdNetworkCount;
        private int createdNodeCount;
        private TestNetwork(TestNode node) { super(node); }
        private TestNetwork() { super(); }
        @Override protected TestNetwork createEmpty() { return new TestNetwork(); }
        @Override protected void onNetworkMerged(TestNetwork absorbed, List<TestNode> movedNodes, List<com.mojang.datafixers.util.Pair<TestNode, TestNode>> movedEdges) {
            copiedNodes += movedNodes.size();
        }
        @Override protected void onGraphSplit(java.util.Set<TestNetwork> created, java.util.Set<TestNode> retained) {
            createdNetworkCount += created.size();
            for (TestNetwork split : created) createdNodeCount += split.nodeCount();
        }
        private TestNode nodeAt(int id) {
            return nodes().stream().filter(node -> node.id == id).findFirst().orElseThrow();
        }
    }
}