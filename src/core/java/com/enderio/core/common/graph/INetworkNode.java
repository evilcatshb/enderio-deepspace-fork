package com.enderio.core.common.graph;

import org.jetbrains.annotations.Nullable;

/** A node owned by exactly one live {@link Network}, or by no network. */
public interface INetworkNode<TNet extends Network<TNet, TNode>, TNode extends INetworkNode<TNet, TNode>> {
    boolean isValid();
    TNet getNetwork();
    void setNetwork(@Nullable TNet network);
    default long getStableSortKey() { return Integer.toUnsignedLong(System.identityHashCode(this)); }
}