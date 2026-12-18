package com.enderio.conduits.common.conduit;

import com.enderio.api.conduit.ConduitData;
import com.enderio.api.conduit.ConduitGraph;
import com.enderio.api.conduit.ConduitNode;
import dev.gigaherz.graph3.Graph;
import dev.gigaherz.graph3.GraphObject;
import dev.gigaherz.graph3.Mergeable;

import java.util.AbstractCollection;
import java.util.Collection;
import java.util.Iterator;

/**
 * Wrap the graph for public API consumption.
 */
public record WrappedConduitGraph<T extends ConduitData<T>>(Graph<Mergeable.Dummy> graph)
    implements ConduitGraph<T> {

    @Override
    public Collection<ConduitNode<T>> getNodes() {
        // Expose a lightweight read-only view. LoadedAwareConduitTicker immediately
        // filters this collection; materializing every graph node here first created
        // a redundant full-network list on every conduit tick.
        return new AbstractCollection<>() {
            @Override
            public Iterator<ConduitNode<T>> iterator() {
                Iterator<GraphObject<Mergeable.Dummy>> objects = graph.getObjects().iterator();
                return new Iterator<>() {
                    @Override public boolean hasNext() { return objects.hasNext(); }
                    @SuppressWarnings("unchecked")
                    @Override public ConduitNode<T> next() { return (ConduitNode<T>) objects.next(); }
                };
            }

            @Override
            public int size() {
                return graph.getObjects().size();
            }
        };
    }
}
