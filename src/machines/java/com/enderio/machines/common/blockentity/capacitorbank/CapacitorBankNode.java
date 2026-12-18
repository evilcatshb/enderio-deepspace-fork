package com.enderio.machines.common.blockentity.capacitorbank;

import com.enderio.core.common.graph.INetworkNode;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/** Persistent graph node. The block entity is only a transient attachment. */
public final class CapacitorBankNode implements INetworkNode<CapacitorBankNetwork, CapacitorBankNode> {
    private final BlockPos pos;
    private final CapacitorTier tier;
    private long capacity;
    private boolean legacyEnergyImported;
    @Nullable private CapacitorBankBlockEntity blockEntity;
    @Nullable private CapacitorBankNetwork network;

    public CapacitorBankNode(CapacitorBankBlockEntity blockEntity) {
        this(blockEntity.getBlockPos(), (CapacitorTier) blockEntity.tier, blockEntity.tier.getStorageCapacity(), false);
        this.blockEntity = blockEntity;
        this.network = new CapacitorBankNetwork(this);
    }

    public static CapacitorBankNode create(BlockPos pos, CapacitorTier tier, long capacity) {
        CapacitorBankNode node = new CapacitorBankNode(pos, tier, capacity);
        node.network = new CapacitorBankNetwork(node);
        return node;
    }
    public CapacitorBankNode(BlockPos pos, CapacitorTier tier, long capacity) {
        this(pos, tier, capacity, false);
    }

    public CapacitorBankNode(BlockPos pos, CapacitorTier tier, long capacity, boolean legacyEnergyImported) {
        this.pos = pos.immutable();
        this.tier = tier;
        this.capacity = Math.max(0, capacity);
        this.legacyEnergyImported = legacyEnergyImported;
    }

    public void attach(CapacitorBankBlockEntity blockEntity) {
        if (!pos.equals(blockEntity.getBlockPos())) throw new IllegalArgumentException("Node position mismatch");
        if (this.blockEntity == blockEntity) return;
        long oldCapacity = capacity;
        this.blockEntity = blockEntity;
        this.capacity = blockEntity.tier.getStorageCapacity();
        if (network != null && oldCapacity != capacity) network.updateNodeCapacity(this, oldCapacity, capacity);
    }

    public void detach(CapacitorBankBlockEntity blockEntity) {
        if (this.blockEntity == blockEntity) this.blockEntity = null;
    }

    @Nullable public CapacitorBankBlockEntity getBlockEntity() { return blockEntity; }
    public boolean hasBlockEntity() { return blockEntity != null && blockEntity.getLevel() != null; }
    public BlockPos getPos() { return pos; }
    public CapacitorTier getTier() { return tier; }
    public long getCapacity() { return capacity; }
    public boolean isLegacyEnergyImported() { return legacyEnergyImported; }
    public boolean importLegacyEnergyOnce(long legacyEnergy) {
        if (legacyEnergyImported) return false;
        if (network != null && network.isValid()) network.importLegacyEnergy(legacyEnergy);
        setLegacyEnergyImported(true);
        return true;
    }
    public void setLegacyEnergyImported(boolean imported) {
        if (legacyEnergyImported != imported) {
            legacyEnergyImported = imported;
            if (network != null && network.isValid()) network.markPersistentDirty();
        }
    }

    public void markDirty() {
        if (hasBlockEntity()) {
            blockEntity.setChanged();
            if (blockEntity.getLevel() != null) {
                blockEntity.getLevel().sendBlockUpdated(pos, blockEntity.getBlockState(), blockEntity.getBlockState(), Block.UPDATE_ALL);
            }
        }
    }

    @Override public long getStableSortKey() { return pos.asLong(); }
    @Override public boolean isValid() { return network != null && network.isValid(); }
    @Override public CapacitorBankNetwork getNetwork() { return Objects.requireNonNull(network, "Orphaned capacitor bank node"); }
    @Override public void setNetwork(@Nullable CapacitorBankNetwork network) { this.network = network; }
}