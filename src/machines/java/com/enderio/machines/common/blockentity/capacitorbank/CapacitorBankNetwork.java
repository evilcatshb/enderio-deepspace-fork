package com.enderio.machines.common.blockentity.capacitorbank;

import com.enderio.api.misc.RedstoneControl;
import com.enderio.core.common.network.CoreNetwork;
import com.enderio.core.common.graph.Network;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Network-owned energy and topology for all connected banks of one tier. */
public final class CapacitorBankNetwork extends Network<CapacitorBankNetwork, CapacitorBankNode> {
    private UUID uuid = UUID.randomUUID();
    private RedstoneControl redstoneControl = RedstoneControl.ALWAYS_ACTIVE;
    private long totalEnergyStored;
    private long pendingEnergy;
    private long totalCapacity;
    private long energyToDistribute;
    private long syncRevision = 1;
    private long stateRevision;
    private long lastBroadcastSyncRevision = -1;
    private final LinkedHashSet<BlockPos> positions = new LinkedHashSet<>();
    private List<BlockPos> positionsSnapshot = List.of();
    private boolean positionsSnapshotDirty = true;
    private final Map<SidedPos, Long> energyIO = new HashMap<>();
    private Runnable dirtyCallback = () -> {};

    public CapacitorBankNetwork(CapacitorBankNode initialNode) {
        super(initialNode);
        totalCapacity = initialNode.getCapacity();
        positions.add(initialNode.getPos());
    }

    public CapacitorBankNetwork(UUID uuid, long energy, long pendingEnergy, RedstoneControl redstoneControl,
                                List<CapacitorBankNode> nodes, List<Pair<CapacitorBankNode, CapacitorBankNode>> edges) {
        super(nodes, edges);
        this.uuid = uuid;
        this.redstoneControl = redstoneControl;
        for (CapacitorBankNode node : nodes) {
            totalCapacity = saturatedAdd(totalCapacity, node.getCapacity());
            positions.add(node.getPos());
        }
        long accounted = Math.max(0, saturatedAdd(energy, pendingEnergy));
        totalEnergyStored = Math.min(accounted, totalCapacity);
        this.pendingEnergy = accounted - totalEnergyStored;
    }

    public CapacitorBankNetwork() { super(); }
    @Override protected CapacitorBankNetwork createEmpty() { return new CapacitorBankNetwork(); }
    @Override protected boolean canConnect(CapacitorBankNode first, CapacitorBankNode second) {
        return first.getTier() == second.getTier();
    }
    @Override protected void onNodesConnected(CapacitorBankNode first, CapacitorBankNode second) { syncRevision++; markPersistentDirty(); }
    @Override protected void onNodesDisconnected(CapacitorBankNode first, CapacitorBankNode second) { syncRevision++; markPersistentDirty(); }

    public UUID getUuid() { return uuid; }
    public long getTotalEnergyStored() { return totalEnergyStored; }
    public long getPendingEnergy() { return pendingEnergy; }
    public long getTotalMaxEnergyStored() { return totalCapacity; }
    public long getTotalEnergyAccounted() { return saturatedAdd(totalEnergyStored, pendingEnergy); }
    public void importLegacyEnergy(long energy) {
        if (energy > 0) setTotalEnergyStored(saturatedAdd(getTotalEnergyAccounted(), energy));
    }

    public void setTotalEnergyStored(long energy) {
        long safe = Math.max(0, energy);
        totalEnergyStored = Math.min(safe, totalCapacity);
        pendingEnergy = safe - totalEnergyStored;
        markPersistentDirty();
    }
    public List<BlockPos> positions() {
        if (positionsSnapshotDirty) {
            positionsSnapshot = List.copyOf(positions);
            positionsSnapshotDirty = false;
        }
        return positionsSnapshot;
    }
    public RedstoneControl getRedstoneControl() { return redstoneControl; }
    public void setDirtyCallback(Runnable callback) { dirtyCallback = callback == null ? () -> {} : callback; }
    public void markPersistentDirty() { dirtyCallback.run(); }

    public void setRedstoneControl(RedstoneControl control) {
        if (redstoneControl == control) return;
        redstoneControl = control;
        for (CapacitorBankNode node : nodes()) {
            if (node.hasBlockEntity()) node.getBlockEntity().applyNetworkRedstoneControl(control);
            node.markDirty();
        }
        markPersistentDirty();
    }

    public int receiveEnergy(BlockPos pos, @Nullable Direction side, int amount, boolean simulate) {
        if (amount <= 0) return 0;
        // Simulation must be observational only. Pending energy already occupies future capacity,
        // so account for it without moving it between the stored and pending buckets.
        if (!simulate) releasePendingEnergy();
        long accounted = Math.min(totalCapacity, saturatedAdd(totalEnergyStored, pendingEnergy));
        long accepted = Math.min((long) amount, Math.max(0L, totalCapacity - accounted));
        if (!simulate && accepted > 0) {
            totalEnergyStored += accepted;
            recordIO(pos, side, accepted);
            markPersistentDirty();
        }
        return (int) accepted;
    }

    public int extractEnergy(BlockPos pos, @Nullable Direction side, int amount, boolean simulate) {
        if (amount <= 0) return 0;
        long extracted = Math.min((long) amount, totalEnergyStored);
        if (!simulate && extracted > 0) {
            totalEnergyStored -= extracted;
            recordIO(pos, side, -extracted);
            markPersistentDirty();
        }
        return (int) extracted;
    }

    public long getEnergyShare(CapacitorBankNode node) {
        if (!node.isValid() || node.getNetwork() != this) return 0;
        return proportional(getTotalEnergyAccounted(), node.getCapacity(), totalCapacity);
    }

    /** Consume a bank's deferred item share, taking overflow escrow before live stored energy. */
    public long consumeEnergyForDrop(long requested) {
        long remaining = Math.max(0, requested);
        long fromPending = Math.min(pendingEnergy, remaining);
        pendingEnergy -= fromPending;
        remaining -= fromPending;
        long fromStored = Math.min(totalEnergyStored, remaining);
        totalEnergyStored -= fromStored;
        long consumed = fromPending + fromStored;
        if (consumed > 0) markPersistentDirty();
        return consumed;
    }
    /** Reserve the proportional share carried by a bank item before removing its node. */
    public long removeNode(CapacitorBankNode node, boolean carryEnergyInItem) {
        return removeNode(node, carryEnergyInItem, null);
    }

    public long removeNode(CapacitorBankNode node, boolean carryEnergyInItem, @Nullable Consumer<CapacitorBankNetwork> onCreated) {
        if (!node.isValid() || node.getNetwork() != this) return 0;
        long itemEnergy = carryEnergyInItem ? getEnergyShare(node) : 0;
        if (itemEnergy > 0) consumeEnergyForDrop(itemEnergy);
        remove(node, onCreated);
        markPersistentDirty();
        return itemEnergy;
    }

    public void updateNodeCapacity(CapacitorBankNode node, long oldCapacity, long newCapacity) {
        if (!node.isValid() || node.getNetwork() != this) return;
        totalCapacity = Math.max(0, saturatedAdd(totalCapacity, newCapacity - oldCapacity));
        positions.add(node.getPos());
        if (totalEnergyStored > totalCapacity) {
            pendingEnergy = saturatedAdd(pendingEnergy, totalEnergyStored - totalCapacity);
            totalEnergyStored = totalCapacity;
        }
        releasePendingEnergy();
        markPersistentDirty();
    }

    public void recordIO(BlockPos pos, @Nullable Direction side, long amount) {
        if (side != null && amount != 0) energyIO.merge(new SidedPos(pos, side), amount, CapacitorBankNetwork::saturatedAdd);
    }

    public long getAddedEnergy() {
        long total = 0;
        for (long value : energyIO.values()) if (value > 0) total = saturatedAdd(total, value);
        return total;
    }

    public long getSendEnergy() {
        long total = 0;
        for (long value : energyIO.values()) if (value < 0) total = saturatedAdd(total, value == Long.MIN_VALUE ? Long.MAX_VALUE : -value);
        return total;
    }

    public void resetIOStats() { energyIO.clear(); }
    public void prepareEnergyToDistribute() { energyToDistribute = totalEnergyStored; }
    public boolean isRedstoneBlocked() {
        switch (redstoneControl) {
            case ALWAYS_ACTIVE: return false;
            case NEVER_ACTIVE: return true;
            case ACTIVE_WITH_SIGNAL:
                for (CapacitorBankNode node : nodes()) {
                    if (node.hasBlockEntity() && !node.getBlockEntity().isLocallyRedstoneBlocked()) return false;
                }
                return true;
            case ACTIVE_WITHOUT_SIGNAL:
                for (CapacitorBankNode node : nodes()) {
                    if (node.hasBlockEntity() && node.getBlockEntity().isLocallyRedstoneBlocked()) return true;
                }
                return false;
            default: return false;
        }
    }

    @Override protected void onNodeAdded(CapacitorBankNode node) {
        totalCapacity = saturatedAdd(totalCapacity, node.getCapacity());
        positions.add(node.getPos());
        positionsSnapshotDirty = true;
        syncRevision++;
        releasePendingEnergy();
        markPersistentDirty();
    }

    @Override protected void onNodeRemoved(CapacitorBankNode node) {
        totalCapacity = Math.max(0, totalCapacity - node.getCapacity());
        positions.remove(node.getPos());
        positionsSnapshotDirty = true;
        syncRevision++;
        if (totalEnergyStored > totalCapacity) {
            pendingEnergy = saturatedAdd(pendingEnergy, totalEnergyStored - totalCapacity);
            totalEnergyStored = totalCapacity;
        }
        markPersistentDirty();
    }

    @Override protected void onNetworkMerged(CapacitorBankNetwork absorbed, List<CapacitorBankNode> movedNodes,
                                             List<Pair<CapacitorBankNode, CapacitorBankNode>> movedEdges) {
        totalCapacity = saturatedAdd(totalCapacity, absorbed.totalCapacity);
        syncRevision++;
        totalEnergyStored = saturatedAdd(totalEnergyStored, absorbed.totalEnergyStored);
        pendingEnergy = saturatedAdd(pendingEnergy, absorbed.pendingEnergy);
        positionsSnapshotDirty = true;
        for (CapacitorBankNode node : movedNodes) {
            positions.add(node.getPos());
            if (node.hasBlockEntity()) node.getBlockEntity().applyNetworkRedstoneControl(redstoneControl);
        }
        absorbed.energyIO.forEach((key, value) -> energyIO.merge(key, value, CapacitorBankNetwork::saturatedAdd));
        absorbed.energyIO.clear();
        absorbed.totalEnergyStored = 0;
        absorbed.pendingEnergy = 0;
        absorbed.totalCapacity = 0;
        absorbed.positions.clear();
        if (totalEnergyStored > totalCapacity) {
            pendingEnergy = saturatedAdd(pendingEnergy, totalEnergyStored - totalCapacity);
            totalEnergyStored = totalCapacity;
        }
        releasePendingEnergy();
        markPersistentDirty();
    }

    @Override protected void onGraphSplit(Set<CapacitorBankNetwork> created, Set<CapacitorBankNode> retainedNodes) {
        List<CapacitorBankNetwork> components = new ArrayList<>(created);
        components.add(this);
        components.sort(Comparator.comparing(component -> component.positions.stream().min(BlockPos::compareTo).orElse(BlockPos.ZERO)));
        long totalEnergy = 0;
        long combinedCapacity = 0;
        for (CapacitorBankNetwork component : components) {
            totalEnergy = saturatedAdd(totalEnergy, component.getTotalEnergyAccounted());
            component.recalculateTopology();
            combinedCapacity = saturatedAdd(combinedCapacity, component.totalCapacity);
            component.redstoneControl = redstoneControl;
        }
        distributeAccountedEnergy(components, totalEnergy, combinedCapacity);
        for (CapacitorBankNetwork component : components) {
            component.syncRevision++;
            component.positionsSnapshotDirty = true;
            component.markPersistentDirty();
        }
    }

    public void distributeEnergy() {
        if (isRedstoneBlocked() || energyToDistribute <= 0) return;
        List<CapacitorBankBlockEntity.SidedEnergy> targets = new ArrayList<>();
        for (CapacitorBankNode node : nodes()) {
            if (node.hasBlockEntity()) targets.addAll(node.getBlockEntity().getValidPushTargets());
        }
        targets.sort(Comparator.comparingDouble(target -> {
            long maximum = Math.max(1, target.storage().getMaxEnergyStored());
            return (double) target.storage().getEnergyStored() / maximum;
        }));
        distributeEnergy(targets);
    }

    long distributeEnergy(List<CapacitorBankBlockEntity.SidedEnergy> targets) {
        long available = Math.min(energyToDistribute, totalEnergyStored);
        long transferred = distributeEnergyEvenlyBetween(available, targets);
        if (transferred > 0) {
            totalEnergyStored -= transferred;
            markPersistentDirty();
        }
        return transferred;
    }

    long distributeEnergyEvenlyBetween(long available, List<CapacitorBankBlockEntity.SidedEnergy> targets) {
        if (available <= 0 || targets.isEmpty()) return 0;
        long remaining = available;
        int remainingTargets = targets.size();
        for (CapacitorBankBlockEntity.SidedEnergy target : targets) {
            if (remaining <= 0) break;
            long share = remaining <= remainingTargets ? remaining : remaining / remainingTargets;
            int request = (int) Math.min(Integer.MAX_VALUE, share);
            int inserted = Math.max(0, Math.min(request, target.storage().receiveEnergy(request, false)));
            if (inserted > 0) {
                energyIO.merge(target.sidedPos(), -(long) inserted, CapacitorBankNetwork::saturatedAdd);
                remaining -= inserted;
            }
            remainingTargets--;
        }
        return available - remaining;
    }

    /** Send a complete topology only to a client that explicitly requested it. */
    public void sendSnapshotToPlayer(ServerPlayer player) {
        sendSnapshot(packet -> CoreNetwork.sendToPlayer(player, packet));
    }

    private void sendSnapshot(Consumer<CapacitorBankSyncPacket> sender) {
        List<BlockPos> snapshot = positions();
        int totalNodes = snapshot.size();
        if (totalNodes == 0) return;
        int chunkCount = (int) Math.max(1L, ((long) totalNodes + CapacitorBankSyncPacket.MAX_NODES_PER_PACKET - 1L)
                / CapacitorBankSyncPacket.MAX_NODES_PER_PACKET);
        long added = getAddedEnergy() / CapacitorBankBlockEntity.AVERAGE_IO_OVER_X_TICKS;
        long send = getSendEnergy() / CapacitorBankBlockEntity.AVERAGE_IO_OVER_X_TICKS;
        for (int chunkIndex = 0; chunkIndex < chunkCount; chunkIndex++) {
            int start = chunkIndex * CapacitorBankSyncPacket.MAX_NODES_PER_PACKET;
            int end = (int) Math.min((long) totalNodes, (long) start + CapacitorBankSyncPacket.MAX_NODES_PER_PACKET);
            sender.accept(new CapacitorBankSyncPacket(uuid, syncRevision, stateRevision, totalEnergyStored, totalCapacity,
                    added, send, totalNodes, chunkIndex, chunkCount, snapshot.subList(start, end)));
        }
    }

    public void tick(ServerLevel serverLevel) {
        distributeEnergy();
        if (syncRevision != lastBroadcastSyncRevision && !positions().isEmpty()) {
            sendSnapshot(packet -> CoreNetwork.sendToDimension(serverLevel.dimension(), packet));
            lastBroadcastSyncRevision = syncRevision;
        }
        if (serverLevel.getGameTime() % CapacitorBankBlockEntity.AVERAGE_IO_OVER_X_TICKS == 0) {
            long added = getAddedEnergy() / CapacitorBankBlockEntity.AVERAGE_IO_OVER_X_TICKS;
            long send = getSendEnergy() / CapacitorBankBlockEntity.AVERAGE_IO_OVER_X_TICKS;
            CoreNetwork.sendToDimension(serverLevel.dimension(), new CapacitorBankStatePacket(
                    uuid, ++stateRevision, totalEnergyStored, totalCapacity, added, send));
            resetIOStats();
        }
    }
    private void recalculateTopology() {
        totalCapacity = 0;
        positions.clear();
        for (CapacitorBankNode node : nodes()) {
            totalCapacity = saturatedAdd(totalCapacity, node.getCapacity());
            positions.add(node.getPos());
        }
    }

    private static void distributeAccountedEnergy(List<CapacitorBankNetwork> components, long energy, long capacity) {
        if (components.isEmpty()) return;
        components.sort(Comparator.comparingLong(network -> network.positions.stream()
                .mapToLong(BlockPos::asLong).min().orElse(Long.MAX_VALUE)));
        long storedBudget = Math.min(energy, capacity);
        long pendingBudget = energy - storedBudget;
        long assignedStored = 0;
        long assignedPending = 0;
        for (CapacitorBankNetwork component : components) {
            long share = capacity == 0 ? 0 : proportional(storedBudget, component.totalCapacity, capacity);
            component.totalEnergyStored = Math.min(share, component.totalCapacity);
            assignedStored += component.totalEnergyStored;
            long pendingShare = capacity == 0 ? 0 : proportional(pendingBudget, component.totalCapacity, capacity);
            component.pendingEnergy = pendingShare;
            assignedPending = saturatedAdd(assignedPending, pendingShare);
        }
        long storedRemainder = storedBudget - assignedStored;
        for (CapacitorBankNetwork component : components) {
            if (storedRemainder <= 0) break;
            long room = component.totalCapacity - component.totalEnergyStored;
            long add = Math.min(room, storedRemainder);
            component.totalEnergyStored += add;
            storedRemainder -= add;
        }
        long pendingRemainder = pendingBudget - assignedPending;
        if (pendingRemainder > 0) components.get(0).pendingEnergy = saturatedAdd(components.get(0).pendingEnergy, pendingRemainder);
    }

    private void releasePendingEnergy() {
        if (pendingEnergy <= 0 || totalEnergyStored >= totalCapacity) return;
        long moved = Math.min(pendingEnergy, totalCapacity - totalEnergyStored);
        totalEnergyStored += moved;
        pendingEnergy -= moved;
    }

    private static long proportional(long value, long numerator, long denominator) {
        if (value <= 0 || numerator <= 0 || denominator <= 0) return 0;
        return BigInteger.valueOf(value).multiply(BigInteger.valueOf(numerator))
                .divide(BigInteger.valueOf(denominator)).min(BigInteger.valueOf(Long.MAX_VALUE)).longValue();
    }

    private static long saturatedAdd(long first, long second) {
        if (second > 0 && first > Long.MAX_VALUE - second) return Long.MAX_VALUE;
        if (second < 0 && first < Long.MIN_VALUE - second) return Long.MIN_VALUE;
        return first + second;
    }

    public record SidedPos(BlockPos pos, @Nullable Direction side) {}
}