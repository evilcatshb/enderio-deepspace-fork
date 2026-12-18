package com.enderio.machines.common.blockentity.capacitorbank;

import com.enderio.api.misc.RedstoneControl;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.event.TickEvent;
import com.enderio.core.common.network.CoreNetwork;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;

/** Dimension-scoped persistent capacitor-bank graph registry. */
public final class CapacitorBankSavedData extends SavedData {
    private static final String DATA_NAME = "enderio_capacitor_bank_networks";
    private static final String KEY_NETWORKS = "Networks";
    private static final String KEY_NODES = "Nodes";
    private static final String KEY_EDGES = "Edges";

    private final Set<CapacitorBankNetwork> networks = new LinkedHashSet<>();
    private final Map<BlockPos, CapacitorBankNode> nodesByPosition = new HashMap<>();
    private final Map<BlockPos, Long> replacementEnergy = new HashMap<>();
    private final Map<BlockPos, Long> dropEnergy = new HashMap<>();

    public static CapacitorBankSavedData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(CapacitorBankSavedData::load, CapacitorBankSavedData::new, DATA_NAME);
    }

    @Nullable public CapacitorBankNode claimNode(BlockPos pos) { return nodesByPosition.get(pos); }
    public void storeReplacementEnergy(BlockPos pos, long amount) {
        long safeAmount = Math.max(0, amount);
        replacementEnergy.merge(pos.immutable(), safeAmount, (first, second) ->
                first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second);
        setDirty();
    }

    public boolean hasReplacementEnergy(BlockPos pos) { return replacementEnergy.containsKey(pos); }
    /** Persistent escrow for a removed bank until its item drop is serialized or a bank is placed at the same position. */
    public void storeDropEnergy(BlockPos pos, long amount) {
        dropEnergy.merge(pos.immutable(), Math.max(0, amount), (first, second) ->
                first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second);
        setDirty();
    }

    public boolean hasDropEnergy(BlockPos pos) { return dropEnergy.containsKey(pos); }

    public long claimDropEnergy(BlockPos pos) {
        Long amount = dropEnergy.remove(pos);
        if (amount != null) setDirty();
        return amount == null ? 0 : amount;
    }

    public long claimReplacementEnergy(BlockPos pos) {
        Long amount = replacementEnergy.remove(pos);
        if (amount != null) setDirty();
        return amount == null ? 0 : amount;
    }

    @Nullable
    public CapacitorBankNetwork findNetwork(UUID uuid) {
        for (CapacitorBankNetwork network : networks) {
            if (network.isValid() && network.getUuid().equals(uuid)) return network;
        }
        return null;
    }
    public void registerNetwork(CapacitorBankNetwork network) {
        if (!network.isValid() || network.isEmpty()) return;
        boolean changed = networks.add(network);
        network.setDirtyCallback(this::setDirty);
        for (CapacitorBankNode node : network.nodes()) {
            CapacitorBankNode previous = nodesByPosition.putIfAbsent(node.getPos(), node);
            if (previous != null && previous != node) {
                throw new IllegalStateException("Duplicate capacitor-bank node at " + node.getPos());
            }
        }
        if (changed) setDirty();
    }

    public void discardNetwork(CapacitorBankNetwork network) {
        if (networks.remove(network)) setDirty();
    }

    public void discardNetwork(CapacitorBankNetwork network, ServerLevel level) {
        if (networks.remove(network)) {
            setDirty();
            CoreNetwork.sendToDimension(level.dimension(), new CapacitorBankRemovePacket(network.getUuid()));
        }
    }

    /** Keep energy from the final node when removal produces no item. */
    private void preserveOrphanedEnergy(CapacitorBankNode node, CapacitorBankNetwork network) {
        if (network.isEmpty()) {
            long energy = network.getTotalEnergyAccounted();
            if (energy > 0) storeDropEnergy(node.getPos(), energy);
        }
    }
    public void nodeRemoved(CapacitorBankNode node, CapacitorBankNetwork network) {
        preserveOrphanedEnergy(node, network);
        nodesByPosition.remove(node.getPos(), node);
        if (network.isValid() && !network.isEmpty()) networks.add(network);
        else networks.remove(network);
        setDirty();
    }

    public void nodeRemoved(CapacitorBankNode node, CapacitorBankNetwork network, ServerLevel level) {
        preserveOrphanedEnergy(node, network);
        nodesByPosition.remove(node.getPos(), node);
        if (network.isValid() && !network.isEmpty()) networks.add(network);
        else {
            networks.remove(network);
            CoreNetwork.sendToDimension(level.dimension(), new CapacitorBankRemovePacket(network.getUuid()));
        }
        setDirty();
    }

    public void topologyChanged(CapacitorBankNetwork network) {
        if (!network.isValid() || network.isEmpty()) networks.remove(network);
        else registerNetwork(network);
        setDirty();
    }

    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.level instanceof ServerLevel serverLevel)) return;
        get(serverLevel).tick(serverLevel);
    }

    private void tick(ServerLevel serverLevel) {
        for (CapacitorBankNetwork network : List.copyOf(networks)) {
            if (!network.isValid() || network.isEmpty()) discardNetwork(network, serverLevel);
            else network.prepareEnergyToDistribute();
        }
        for (CapacitorBankNetwork network : List.copyOf(networks)) {
            if (network.isValid() && !network.isEmpty()) network.tick(serverLevel);
        }
    }
    @Override public CompoundTag save(CompoundTag root) {
        ListTag networkTags = new ListTag();
        for (CapacitorBankNetwork network : networks) {
            if (!network.isValid() || network.isEmpty()) continue;
            CompoundTag data = new CompoundTag();
            data.putUUID("UUID", network.getUuid());
            data.putLong("Energy", network.getTotalEnergyStored());
            data.putLong("PendingEnergy", network.getPendingEnergy());
            data.putInt("RedstoneControl", network.getRedstoneControl().ordinal());

            ListTag nodeTags = new ListTag();
            for (CapacitorBankNode node : network.nodes()) {
                CompoundTag nodeTag = new CompoundTag();
                nodeTag.putLong("Pos", node.getPos().asLong());
                nodeTag.putInt("Tier", node.getTier().ordinal());
                nodeTag.putLong("Capacity", node.getCapacity());
                nodeTag.putBoolean("LegacyImported", node.isLegacyEnergyImported());
                nodeTags.add(nodeTag);
            }
            data.put(KEY_NODES, nodeTags);

            ListTag edgeTags = new ListTag();
            for (Pair<CapacitorBankNode, CapacitorBankNode> edge : network.edges()) {
                CompoundTag edgeTag = new CompoundTag();
                edgeTag.putLong("A", edge.getFirst().getPos().asLong());
                edgeTag.putLong("B", edge.getSecond().getPos().asLong());
                edgeTags.add(edgeTag);
            }
            data.put(KEY_EDGES, edgeTags);
            networkTags.add(data);
        }
        root.put(KEY_NETWORKS, networkTags);
        ListTag replacementTags = new ListTag();
        replacementEnergy.forEach((pos, amount) -> {
            CompoundTag entry = new CompoundTag();
            entry.putLong("Pos", pos.asLong());
            entry.putLong("Energy", amount);
            replacementTags.add(entry);
        });
        root.put("ReplacementEnergy", replacementTags);
        ListTag dropTags = new ListTag();
        dropEnergy.forEach((pos, amount) -> {
            CompoundTag entry = new CompoundTag();
            entry.putLong("Pos", pos.asLong());
            entry.putLong("Energy", amount);
            dropTags.add(entry);
        });
        root.put("DropEnergy", dropTags);
        return root;
    }

    static CapacitorBankSavedData load(CompoundTag root) {
        CapacitorBankSavedData result = new CapacitorBankSavedData();
        ListTag dropTags = root.getList("DropEnergy", Tag.TAG_COMPOUND);
        for (int i = 0; i < dropTags.size(); i++) {
            CompoundTag entry = dropTags.getCompound(i);
            BlockPos pos = BlockPos.of(entry.getLong("Pos"));
            long amount = Math.max(0, entry.getLong("Energy"));
            result.dropEnergy.merge(pos, amount, (first, second) -> first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second);
        }
        ListTag networkTags = root.getList(KEY_NETWORKS, Tag.TAG_COMPOUND);
        ListTag replacementTags = root.getList("ReplacementEnergy", Tag.TAG_COMPOUND);
        for (int i = 0; i < replacementTags.size(); i++) {
            CompoundTag entry = replacementTags.getCompound(i);
            BlockPos pos = BlockPos.of(entry.getLong("Pos"));
            long amount = Math.max(0, entry.getLong("Energy"));
            result.replacementEnergy.merge(pos, amount, (first, second) -> first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second);
        }
        for (int i = 0; i < networkTags.size(); i++) {
            CompoundTag data = networkTags.getCompound(i);
            try {
                CapacitorBankNetwork network = readNetwork(data);
                network.setDirtyCallback(result::setDirty);
                result.networks.add(network);
                for (CapacitorBankNode node : network.nodes()) {
                    CapacitorBankNode previous = result.nodesByPosition.putIfAbsent(node.getPos(), node);
                    if (previous != null) throw new IllegalStateException("Duplicate node position " + node.getPos());
                }
            } catch (RuntimeException exception) {
                // Do not silently discard malformed topology; fail the level load with a useful location.
                throw new IllegalStateException("Failed to load capacitor-bank network entry " + i, exception);
            }
        }
        return result;
    }

    private static CapacitorBankNetwork readNetwork(CompoundTag data) {
        UUID uuid = data.hasUUID("UUID") ? data.getUUID("UUID") : UUID.randomUUID();
        int redstoneId = data.getInt("RedstoneControl");
        RedstoneControl[] controls = RedstoneControl.values();
        RedstoneControl redstone = redstoneId >= 0 && redstoneId < controls.length ? controls[redstoneId] : RedstoneControl.ALWAYS_ACTIVE;

        List<CapacitorBankNode> nodes = new ArrayList<>();
        Map<BlockPos, CapacitorBankNode> byPosition = new HashMap<>();
        ListTag nodeTags = data.getList(KEY_NODES, Tag.TAG_COMPOUND);
        for (int i = 0; i < nodeTags.size(); i++) {
            CompoundTag nodeTag = nodeTags.getCompound(i);
            int tierId = nodeTag.getInt("Tier");
            CapacitorTier[] tiers = CapacitorTier.values();
            if (tierId < 0 || tierId >= tiers.length) throw new IllegalArgumentException("Invalid capacitor tier " + tierId);
            BlockPos pos = BlockPos.of(nodeTag.getLong("Pos"));
            long capacity = Math.max(0, nodeTag.getLong("Capacity"));
            CapacitorBankNode node = new CapacitorBankNode(pos, tiers[tierId], capacity, nodeTag.getBoolean("LegacyImported"));
            if (byPosition.put(pos, node) != null) throw new IllegalArgumentException("Duplicate node " + pos);
            nodes.add(node);
        }
        if (nodes.isEmpty()) throw new IllegalArgumentException("Saved network contains no nodes");

        List<Pair<CapacitorBankNode, CapacitorBankNode>> edges = new ArrayList<>();
        ListTag edgeTags = data.getList(KEY_EDGES, Tag.TAG_COMPOUND);
        for (int i = 0; i < edgeTags.size(); i++) {
            CompoundTag edgeTag = edgeTags.getCompound(i);
            CapacitorBankNode first = byPosition.get(BlockPos.of(edgeTag.getLong("A")));
            CapacitorBankNode second = byPosition.get(BlockPos.of(edgeTag.getLong("B")));
            if (first == null || second == null || first == second) throw new IllegalArgumentException("Invalid saved graph edge " + i);
            if (first.getTier() != second.getTier()) throw new IllegalArgumentException("Mixed-tier capacitor network edge " + i);
            edges.add(Pair.of(first, second));
        }
        return new CapacitorBankNetwork(uuid, Math.max(0, data.getLong("Energy")), Math.max(0, data.getLong("PendingEnergy")), redstone, nodes, edges);
    }
}