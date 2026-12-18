package com.enderio.core.common.graph;

import com.google.common.base.Preconditions;
import com.google.common.graph.ElementOrder;
import com.google.common.graph.GraphBuilder;
import com.google.common.graph.MutableGraph;
import com.mojang.datafixers.util.Pair;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Graph-backed network with union-by-size merging and component-aware splitting.
 * The larger graph always absorbs the smaller graph; this is important for
 * capacitor-bank networks, where loading a singleton must never copy a huge graph.
 */
@SuppressWarnings("UnstableApiUsage")
public abstract class Network<TNet extends Network<TNet, TNode>, TNode extends INetworkNode<TNet, TNode>> {
    final MutableGraph<TNode> graph = GraphBuilder.undirected()
            .allowsSelfLoops(false)
            .nodeOrder(ElementOrder.stable())
            .incidentEdgeOrder(ElementOrder.stable())
            .build();
    boolean discarded;

    protected Network(TNode initialNode) {
        Preconditions.checkNotNull(initialNode, "initialNode");
        Preconditions.checkArgument(!initialNode.isValid(), "Initial node already belongs to a network");
        graph.addNode(initialNode);
        initialNode.setNetwork(self());
    }

    protected Network(List<TNode> nodes, List<Pair<TNode, TNode>> edges) {
        Preconditions.checkArgument(!nodes.isEmpty(), "Cannot create an empty network");
        for (TNode node : nodes) {
            Preconditions.checkArgument(!node.isValid(), "Node already belongs to a network");
            graph.addNode(node);
            node.setNetwork(self());
        }
        for (Pair<TNode, TNode> edge : edges) {
            Preconditions.checkArgument(graph.nodes().contains(edge.getFirst()) && graph.nodes().contains(edge.getSecond()), "Edge references an unknown node");
            graph.putEdge(edge.getFirst(), edge.getSecond());
        }
    }

    /** Reserved for constructing the empty destination used during a split. */
    protected Network() {}

    public final boolean isValid() { return !discarded; }
    public final boolean isDiscarded() { return discarded; }
    public final int nodeCount() { ensureLive(); return graph.nodes().size(); }
    public final boolean isEmpty() { ensureLive(); return graph.nodes().isEmpty(); }
    public final boolean contains(TNode node) { ensureLive(); return graph.nodes().contains(node); }
    public final Set<TNode> nodes() { ensureLive(); return Collections.unmodifiableSet(graph.nodes()); }
    public final Set<TNode> neighbors(TNode node) { ensureLive(); return Collections.unmodifiableSet(graph.adjacentNodes(node)); }
    public final List<Pair<TNode, TNode>> edges() {
        ensureLive();
        List<Pair<TNode, TNode>> result = new ArrayList<>(graph.edges().size());
        graph.edges().forEach(edge -> result.add(Pair.of(edge.nodeU(), edge.nodeV())));
        return result;
    }

    /** Connects nodes and returns the network that owns both after the merge. */
    public final TNet connect(TNode node, TNode neighbor) { return connect(node, neighbor, null); }

    public final TNet connect(TNode node, TNode neighbor, @Nullable Consumer<TNet> onDiscarded) {
        ensureLive();
        Preconditions.checkArgument(node != neighbor, "Cannot connect a node to itself");
        Preconditions.checkArgument(contains(node), "Source node is not in this network");
        Preconditions.checkNotNull(neighbor, "neighbor");
        Preconditions.checkArgument(canConnect(node, neighbor), "Incompatible network node types");

        TNet receiver = self();
        if (neighbor.isValid()) {
            TNet other = neighbor.getNetwork();
            if (other != receiver) {
                receiver = mergeLarger(receiver, other, onDiscarded);
            }
        } else {
            receiver.graph.addNode(neighbor);
            neighbor.setNetwork(receiver);
            receiver.onNodeAdded(neighbor);
        }
        if (receiver.graph.putEdge(node, neighbor)) receiver.onNodesConnected(node, neighbor);
        return receiver;
    }

    /** Connects all neighbours, selecting the largest participating graph first. */
    public final TNet connectMany(TNode node, List<TNode> neighbors, @Nullable Consumer<TNet> onDiscarded) {
        ensureLive();
        Preconditions.checkArgument(contains(node), "Source node is not in this network");
        Set<TNet> networks = new LinkedHashSet<>();
        networks.add(self());
        for (TNode neighbor : neighbors) {
            Preconditions.checkArgument(neighbor != node, "Cannot connect a node to itself");
            Preconditions.checkArgument(canConnect(node, neighbor), "Incompatible network node types");
            if (neighbor.isValid()) networks.add(neighbor.getNetwork());
        }
        TNet receiver = networks.stream().min(Comparator.comparingInt((TNet network) -> network.nodeCount()).reversed()
                .thenComparingLong(Network::stableSortKey)).orElse(self());
        for (TNet network : networks) {
            if (network != receiver && network.isValid()) receiver = mergeLarger(receiver, network, onDiscarded);
        }
        for (TNode neighbor : neighbors) {
            if (!neighbor.isValid()) {
                receiver.graph.addNode(neighbor);
                neighbor.setNetwork(receiver);
                receiver.onNodeAdded(neighbor);
            }
        if (receiver.graph.putEdge(node, neighbor)) receiver.onNodesConnected(node, neighbor);
        }
        return receiver;
    }

    private static <N extends Network<N, T>, T extends INetworkNode<N, T>> N mergeLarger(
            N first, N second, @Nullable Consumer<N> onDiscarded) {
        Preconditions.checkArgument(first.isValid() && second.isValid(), "Cannot merge a discarded network");
        if (first == second) return first;
        N receiver = first.nodeCount() >= second.nodeCount() ? first : second;
        N absorbed = receiver == first ? second : first;

        // Snapshot only the smaller graph. Never clone the established larger graph.
        List<T> movedNodes = new ArrayList<>(absorbed.graph.nodes());
        List<Pair<T, T>> movedEdges = absorbed.edges();
        for (T node : movedNodes) receiver.graph.addNode(node);
        for (Pair<T, T> edge : movedEdges) receiver.graph.putEdge(edge.getFirst(), edge.getSecond());
        for (T node : movedNodes) node.setNetwork(receiver);
        receiver.onNetworkMerged(absorbed, movedNodes, movedEdges);
        absorbed.discarded = true;
        for (T node : movedNodes) absorbed.graph.removeNode(node);
        if (onDiscarded != null) onDiscarded.accept(absorbed);
        return receiver;
    }

    public final void disconnect(TNode first, TNode second) { disconnect(first, second, null); }
    public final void disconnect(TNode first, TNode second, @Nullable Consumer<TNet> onCreated) {
        ensureLive();
        Preconditions.checkArgument(first != second && first.isValid() && second.isValid(), "Invalid disconnect nodes");
        Preconditions.checkArgument(contains(first) && contains(second), "Nodes do not belong to this network");
        if (!graph.removeEdge(first, second)) return;
        splitIfRequired(onCreated);
        onNodesDisconnected(first, second);
    }

    public final void remove(TNode node) { remove(node, null); }
    public final void remove(TNode node, @Nullable Consumer<TNet> onCreated) {
        ensureLive();
        Preconditions.checkArgument(node.isValid() && contains(node), "Node does not belong to this network");
        graph.removeNode(node);
        node.setNetwork(null);
        onNodeRemoved(node);
        splitIfRequired(onCreated);
    }

    private void splitIfRequired(@Nullable Consumer<TNet> onCreated) {
        if (graph.nodes().size() < 2) return;
        List<Set<TNode>> components = new ArrayList<>();
        Set<TNode> unseen = new LinkedHashSet<>(graph.nodes());
        while (!unseen.isEmpty()) {
            TNode start = unseen.iterator().next();
            Set<TNode> component = new LinkedHashSet<>();
            Queue<TNode> queue = new ArrayDeque<>();
            queue.add(start); unseen.remove(start); component.add(start);
            while (!queue.isEmpty()) {
                TNode current = queue.remove();
                for (TNode adjacent : graph.adjacentNodes(current)) {
                    if (unseen.remove(adjacent)) { component.add(adjacent); queue.add(adjacent); }
                }
            }
            components.add(component);
        }
        if (components.size() <= 1) return;

        // Keep the largest component in-place to avoid moving/copying the majority graph.
        components.sort(Comparator.comparingInt((Set<TNode> component) -> component.size()).reversed()
                .thenComparingLong(component -> component.stream().mapToLong(INetworkNode::getStableSortKey).min().orElse(Long.MAX_VALUE)));
        Set<TNode> retained = components.get(0);
        Set<TNet> created = new LinkedHashSet<>();
        java.util.Map<TNode, Integer> componentByNode = new java.util.HashMap<>();
        for (int i = 0; i < components.size(); i++) {
            for (TNode node : components.get(i)) componentByNode.put(node, i);
        }
        List<List<Pair<TNode, TNode>>> edgesByComponent = new ArrayList<>();
        for (int i = 0; i < components.size(); i++) edgesByComponent.add(new ArrayList<>());
        for (Pair<TNode, TNode> edge : edges()) {
            Integer firstIndex = componentByNode.get(edge.getFirst());
            Integer secondIndex = componentByNode.get(edge.getSecond());
            if (firstIndex != null && firstIndex.equals(secondIndex) && firstIndex > 0) {
                edgesByComponent.get(firstIndex).add(edge);
            }
        }
        for (int i = 1; i < components.size(); i++) {
            Set<TNode> component = components.get(i);
            TNet split = createEmpty();
            List<TNode> moved = new ArrayList<>(component);
            List<Pair<TNode, TNode>> componentEdges = edgesByComponent.get(i);
            for (TNode node : moved) split.graph.addNode(node);
            for (Pair<TNode, TNode> edge : componentEdges) split.graph.putEdge(edge.getFirst(), edge.getSecond());
            for (TNode node : moved) { graph.removeNode(node); node.setNetwork(split); }
            split.onNodesMovedInto(moved, componentEdges);
            created.add(split);
        }
        onGraphSplit(created, retained);
        if (onCreated != null) for (TNet network : created) onCreated.accept(network);
    }

    protected boolean canConnect(TNode first, TNode second) { return true; }
    protected void onNodeAdded(TNode node) {}
    protected void onNodesConnected(TNode first, TNode second) {}
    protected void onNodesDisconnected(TNode first, TNode second) {}
    protected void onNodeRemoved(TNode node) {}
    protected void onNetworkMerged(TNet absorbed, List<TNode> movedNodes, List<Pair<TNode, TNode>> movedEdges) {}
    protected void onNodesMovedInto(List<TNode> movedNodes, List<Pair<TNode, TNode>> movedEdges) {
        for (TNode node : movedNodes) onNodeAdded(node);
        for (Pair<TNode, TNode> edge : movedEdges) onNodesConnected(edge.getFirst(), edge.getSecond());
    }
    protected void onGraphSplit(Set<TNet> created, Set<TNode> retainedNodes) {}
    private long stableSortKey() {
        ensureLive();
        return graph.nodes().stream().mapToLong(INetworkNode::getStableSortKey).min().orElse(Long.MAX_VALUE);
    }

    protected abstract TNet createEmpty();

    public final List<TNode> createNodeList() { return List.copyOf(nodes()); }

    protected final void ensureLive() { Preconditions.checkState(!discarded, "Network has been discarded by a merge"); }

    @SuppressWarnings("unchecked")
    private TNet self() { return (TNet) this; }
}