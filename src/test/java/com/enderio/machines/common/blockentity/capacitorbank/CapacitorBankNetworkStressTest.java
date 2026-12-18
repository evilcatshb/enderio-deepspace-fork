package com.enderio.machines.common.blockentity.capacitorbank;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.core.Direction;
import net.minecraftforge.energy.IEnergyStorage;
import com.enderio.machines.common.item.CapacitorBankItemEnergyNbt;
import io.netty.buffer.Unpooled;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Executable persistence, capacity and split invariants; run with capacitorBankStressTest. */
public final class CapacitorBankNetworkStressTest {
    public static void main(String[] args) {
        testSplitEnergyConservation();
        testDeterministicSplitRemainder();
        testLegacyEnergyImportOnce();
        testLegacyEnergyNbtInput();
        testNetworkEnergyDistribution();
        testReceiveSimulationIsPure();
        testNoDropRemovalPreservesEnergy();
        testLastNodeNoDropEscrow();
        testGridArrangement(10);
        testGridArrangement(16);
        testGridArrangement(20);
        testMixedTierRejection();
        testReplacementEnergyTransfer();
        testOverflowItemEnergyRoundTrip();
        testNoDropEscrowRestore();
        testTopologySnapshotCacheAfterMerge();
        testStateOnlySyncPreservesTopology();
        testLargePositionPacket();
        testLargeSavedTopologyRoundTrip();
        System.gc();
        long usedHeap = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        System.out.println("PASS: 1000/4096/8000-node capacitor grids, >4096 sync, 4097-node persistence, migration, escrow, split and distribution. Post-GC heap=" + (usedHeap / (1024 * 1024)) + " MiB");
    }

    private static void testSplitEnergyConservation() {
        CapacitorBankNode left = CapacitorBankNode.create(new BlockPos(0, 64, 0), CapacitorTier.BASIC, 1000);
        CapacitorBankNode middle = CapacitorBankNode.create(new BlockPos(1, 64, 0), CapacitorTier.BASIC, 1000);
        CapacitorBankNode right = CapacitorBankNode.create(new BlockPos(2, 64, 0), CapacitorTier.BASIC, 1000);
        CapacitorBankNetwork network = left.getNetwork().connect(left, middle);
        network.connect(middle, right);
        network.receiveEnergy(left.getPos(), null, 2100, false);
        CapacitorBankSavedData saved = new CapacitorBankSavedData();
        saved.registerNetwork(network);
        long before = network.getTotalEnergyAccounted();
        long itemShare = network.getEnergyShare(middle);
        long removedShare = network.removeNode(middle, true, saved::registerNetwork);
        if (removedShare != itemShare) throw new AssertionError("Removed bank share mismatch");
        saved.nodeRemoved(middle, network);
        saved.storeDropEnergy(middle.getPos(), removedShare);

        long afterSplit = 0;
        for (CapacitorBankNetwork component : java.util.Set.of(left.getNetwork(), right.getNetwork())) {
            afterSplit += component.getTotalEnergyAccounted();
            if (component.getTotalEnergyStored() > component.getTotalMaxEnergyStored()) {
                throw new AssertionError("Split network exceeded capacity");
            }
        }
        long carried = saved.claimDropEnergy(middle.getPos());
        if (afterSplit + carried != before) throw new AssertionError("Energy was not conserved across split and item escrow");
        if (saved.hasDropEnergy(middle.getPos())) throw new AssertionError("Drop escrow was not consumed exactly once");
    }

    private static void testLegacyEnergyImportOnce() {
        CapacitorBankNode node = CapacitorBankNode.create(new BlockPos(4, 64, 4), CapacitorTier.BASIC, 2000);
        if (!node.importLegacyEnergyOnce(1200)) throw new AssertionError("Initial legacy energy import was skipped");
        if (node.importLegacyEnergyOnce(1200)) throw new AssertionError("Legacy energy was imported twice in one session");
        if (node.getNetwork().getTotalEnergyStored() != 1200) throw new AssertionError("Legacy energy import amount is wrong");

        CapacitorBankSavedData saved = new CapacitorBankSavedData();
        saved.registerNetwork(node.getNetwork());
        CapacitorBankSavedData restored = CapacitorBankSavedData.load(saved.save(new CompoundTag()));
        CapacitorBankNode restoredNode = restored.claimNode(node.getPos());
        if (restoredNode == null || !restoredNode.isLegacyEnergyImported()) throw new AssertionError("Legacy marker did not survive restart");
        if (restoredNode.importLegacyEnergyOnce(1200)) throw new AssertionError("Legacy energy re-imported after restart");
        if (restoredNode.getNetwork().getTotalEnergyStored() != 1200) throw new AssertionError("Restart duplicated legacy energy");
    }

    private static void testDeterministicSplitRemainder() {
        for (int run = 0; run < 3; run++) {
            CapacitorBankNode left = CapacitorBankNode.create(new BlockPos(0, 64, 0), CapacitorTier.BASIC, 1000);
            CapacitorBankNode middle = CapacitorBankNode.create(new BlockPos(1, 64, 0), CapacitorTier.BASIC, 1000);
            CapacitorBankNode right = CapacitorBankNode.create(new BlockPos(2, 64, 0), CapacitorTier.BASIC, 1000);
            CapacitorBankNetwork network = left.getNetwork().connect(left, middle);
            network.connect(middle, right);
            network.receiveEnergy(left.getPos(), null, 2101, false);
            long itemShare = network.removeNode(middle, true, ignored -> {});
            if (itemShare != 700) throw new AssertionError("Unexpected proportional drop share for deterministic split");
            if (left.getNetwork().getTotalEnergyStored() != 701 || right.getNetwork().getTotalEnergyStored() != 700) {
                throw new AssertionError("Split rounding remainder was not allocated deterministically by position");
            }
        }
    }
    private static void testLegacyEnergyNbtInput() {
        CompoundTag legacyRoot = new CompoundTag();
        CompoundTag legacyEnergy = new CompoundTag();
        legacyEnergy.putInt("EnergyStored", 321);
        legacyRoot.put("Energy", legacyEnergy);
        CapacitorBankItemEnergyNbt.LegacyEnergy parsed = CapacitorBankItemEnergyNbt.readLegacyEnergy(legacyRoot);
        if (parsed.storedEnergy() != 321 || parsed.pendingEnergy() != 0 || parsed.networkPayload()) {
            throw new AssertionError("Existing 1.20.1 Energy/EnergyStored NBT was not read as legacy input");
        }

        CompoundTag nestedLegacyRoot = new CompoundTag();
        CompoundTag blockEntityTag = new CompoundTag();
        CompoundTag nestedEnergy = new CompoundTag();
        nestedEnergy.putInt("EnergyStored", 456);
        nestedEnergy.putLong("PendingEnergy", 12);
        blockEntityTag.put("Energy", nestedEnergy);
        nestedLegacyRoot.put("BlockEntityTag", blockEntityTag);
        CapacitorBankItemEnergyNbt.LegacyEnergy nestedParsed = CapacitorBankItemEnergyNbt.readLegacyEnergy(nestedLegacyRoot);
        if (nestedParsed.storedEnergy() != 456 || nestedParsed.pendingEnergy() != 12) {
            throw new AssertionError("Nested legacy BlockEntityTag energy was not read");
        }
        CompoundTag newRoot = new CompoundTag();
        CapacitorBankItemEnergyNbt.setEnergyTag(newRoot, 100, 900);
        CapacitorBankItemEnergyNbt.LegacyEnergy itemPayload = CapacitorBankItemEnergyNbt.readLegacyEnergy(
                newRoot.getCompound("BlockEntityTag"));
        if (itemPayload.storedEnergy() != 100 || itemPayload.pendingEnergy() != 900 || !itemPayload.networkPayload()) {
            throw new AssertionError("New item energy/pending payload did not round-trip through legacy-compatible NBT");
        }
    }
    private static void testNetworkEnergyDistribution() {
        BlockPos sourcePos = new BlockPos(0, 64, 0);
        CapacitorBankNode source = CapacitorBankNode.create(sourcePos, CapacitorTier.BASIC, 2000);
        CapacitorBankNetwork network = source.getNetwork();
        network.receiveEnergy(sourcePos, null, 1000, false);
        network.prepareEnergyToDistribute();
        network.receiveEnergy(sourcePos, null, 500, false); // Must wait until the next network tick.

        TestEnergyStorage small = new TestEnergyStorage(100);
        TestEnergyStorage large = new TestEnergyStorage(1000);
        List<CapacitorBankBlockEntity.SidedEnergy> targets = List.of(
                new CapacitorBankBlockEntity.SidedEnergy(new CapacitorBankNetwork.SidedPos(sourcePos, Direction.NORTH), small),
                new CapacitorBankBlockEntity.SidedEnergy(new CapacitorBankNetwork.SidedPos(sourcePos, Direction.SOUTH), large));
        long transferred = network.distributeEnergy(targets);
        if (transferred != 1000 || small.energy != 100 || large.energy != 900) {
            throw new AssertionError("Network did not distribute energy fairly across available receiver capacity");
        }
        if (network.getTotalEnergyStored() != 500 || network.getSendEnergy() != 1000) {
            throw new AssertionError("Network distribution duplicated energy or misreported output");
        }
        if (network.getTotalEnergyStored() + small.energy + large.energy != 1500) {
            throw new AssertionError("Energy was not conserved across external distribution");
        }

        network.prepareEnergyToDistribute();
        long secondTransfer = network.distributeEnergy(targets);
        if (secondTransfer != 100 || network.getTotalEnergyStored() != 400) {
            throw new AssertionError("Distribution did not respect remaining receiver capacity");
        }
    }

    private static final class TestEnergyStorage implements IEnergyStorage {
        private final int capacity;
        private int energy;
        private TestEnergyStorage(int capacity) { this.capacity = capacity; }
        @Override public int receiveEnergy(int maxReceive, boolean simulate) {
            int accepted = Math.min(Math.max(0, maxReceive), capacity - energy);
            if (!simulate) energy += accepted;
            return accepted;
        }
        @Override public int extractEnergy(int maxExtract, boolean simulate) {
            int extracted = Math.min(Math.max(0, maxExtract), energy);
            if (!simulate) energy -= extracted;
            return extracted;
        }
        @Override public int getEnergyStored() { return energy; }
        @Override public int getMaxEnergyStored() { return capacity; }
        @Override public boolean canExtract() { return energy > 0; }
        @Override public boolean canReceive() { return energy < capacity; }
    }
    private static void testReceiveSimulationIsPure() {
        BlockPos pos = new BlockPos(0, 64, 0);
        CapacitorBankNode node = CapacitorBankNode.create(pos, CapacitorTier.BASIC, 1000);
        CapacitorBankNetwork network = node.getNetwork();
        network.receiveEnergy(pos, Direction.UP, 250, false);
        long energyBefore = network.getTotalEnergyAccounted();
        long addedBefore = network.getAddedEnergy();
        int simulated = network.receiveEnergy(pos, Direction.UP, 500, true);
        if (simulated != 500) throw new AssertionError("Simulated receive returned the wrong accepted amount");
        if (network.getTotalEnergyAccounted() != energyBefore || network.getAddedEnergy() != addedBefore) {
            throw new AssertionError("Simulated receive mutated network energy or IO accounting");
        }
    }

    private static void testNoDropRemovalPreservesEnergy() {
        BlockPos removedPos = new BlockPos(0, 64, 0);
        BlockPos survivorPos = new BlockPos(1, 64, 0);
        CapacitorBankNode removed = CapacitorBankNode.create(removedPos, CapacitorTier.BASIC, 1000);
        CapacitorBankNode survivor = CapacitorBankNode.create(survivorPos, CapacitorTier.BASIC, 1000);
        CapacitorBankNetwork network = removed.getNetwork().connect(removed, survivor);
        network.receiveEnergy(removedPos, null, 2000, false);
        CapacitorBankSavedData saved = new CapacitorBankSavedData();
        saved.registerNetwork(network);
        long before = network.getTotalEnergyAccounted();

        network.removeNode(removed, false, saved::registerNetwork);
        saved.nodeRemoved(removed, network);
        if (saved.hasDropEnergy(removedPos)) throw new AssertionError("No-drop removal incorrectly created item escrow");
        if (network.getTotalEnergyAccounted() != before) throw new AssertionError("No-drop removal discarded network energy");
        if (network.getTotalEnergyStored() > network.getTotalMaxEnergyStored()) {
            throw new AssertionError("No-drop removal exceeded surviving capacity instead of retaining overflow");
        }

        CapacitorBankSavedData restored = CapacitorBankSavedData.load(saved.save(new CompoundTag()));
        CapacitorBankNode restoredSurvivor = restored.claimNode(survivorPos);
        if (restoredSurvivor == null || restoredSurvivor.getNetwork().getTotalEnergyAccounted() != before) {
            throw new AssertionError("No-drop pending energy did not survive SavedData reload");
        }
        CapacitorBankNode replacement = CapacitorBankNode.create(removedPos, CapacitorTier.BASIC, 1000);
        restored.registerNetwork(replacement.getNetwork());
        CapacitorBankNetwork merged = restoredSurvivor.getNetwork().connect(restoredSurvivor, replacement, restored::discardNetwork);
        restored.registerNetwork(merged);
        if (merged.getTotalEnergyStored() != before || merged.getTotalEnergyAccounted() != before) {
            throw new AssertionError("Pending energy was not released exactly once when capacity returned");
        }
    }
    private static void testLastNodeNoDropEscrow() {
        BlockPos pos = new BlockPos(3, 64, 7);
        CapacitorBankNode node = CapacitorBankNode.create(pos, CapacitorTier.BASIC, 1000);
        CapacitorBankNetwork network = node.getNetwork();
        network.receiveEnergy(pos, null, 750, false);
        CapacitorBankSavedData saved = new CapacitorBankSavedData();
        saved.registerNetwork(network);

        network.removeNode(node, false, saved::registerNetwork);
        saved.nodeRemoved(node, network);
        if (saved.findNetwork(network.getUuid()) != null) throw new AssertionError("Empty network was retained after final-node removal");
        if (!saved.hasDropEnergy(pos)) {
            throw new AssertionError("Final-node no-drop energy was not retained in persistent escrow");
        }

        CapacitorBankSavedData restored = CapacitorBankSavedData.load(saved.save(new CompoundTag()));
        if (!restored.hasDropEnergy(pos) || restored.claimDropEnergy(pos) != 750) {
            throw new AssertionError("Final-node no-drop escrow did not survive SavedData reload");
        }
        CapacitorBankNode replacement = CapacitorBankNode.create(pos, CapacitorTier.BASIC, 1000);
        replacement.importLegacyEnergyOnce(750);
        if (replacement.getNetwork().getTotalEnergyStored() != 750) {
            throw new AssertionError("A later bank placement did not recover orphaned energy");
        }
    }
    private static void testGridArrangement(int side) {
        CapacitorBankNode[][][] grid = new CapacitorBankNode[side][side][side];
        for (int x = 0; x < side; x++) {
            for (int y = 0; y < side; y++) {
                for (int z = 0; z < side; z++) {
                    grid[x][y][z] = CapacitorBankNode.create(new BlockPos(x, 64 + y, z), CapacitorTier.BASIC, 1);
                }
            }
        }
        for (int x = 0; x < side; x++) {
            for (int y = 0; y < side; y++) {
                for (int z = 0; z < side; z++) {
                    CapacitorBankNode node = grid[x][y][z];
                    if (x + 1 < side) node.getNetwork().connect(node, grid[x + 1][y][z]);
                    if (y + 1 < side) node.getNetwork().connect(node, grid[x][y + 1][z]);
                    if (z + 1 < side) node.getNetwork().connect(node, grid[x][y][z + 1]);
                }
            }
        }
        CapacitorBankNetwork network = grid[0][0][0].getNetwork();
        int expectedNodes = side * side * side;
        int expectedEdges = 3 * side * side * (side - 1);
        if (network.nodeCount() != expectedNodes) throw new AssertionError(side + "^3 grid node count mismatch");
        if (network.edges().size() != expectedEdges) throw new AssertionError(side + "^3 grid edge count mismatch");
        if (network.positions().size() != expectedNodes) throw new AssertionError(side + "^3 grid position index mismatch");
        if (network.receiveEnergy(BlockPos.ZERO, null, expectedNodes, false) != expectedNodes) throw new AssertionError("Grid energy fill failed");
        if (network.getTotalEnergyStored() > network.getTotalMaxEnergyStored()) throw new AssertionError("Grid exceeded capacity");
    }
    private static void testMixedTierRejection() {
        CapacitorBankNode basic = CapacitorBankNode.create(new BlockPos(0, 64, 0), CapacitorTier.BASIC, 1000);
        CapacitorBankNode advanced = CapacitorBankNode.create(new BlockPos(1, 64, 0), CapacitorTier.ADVANCED, 2000);
        try {
            basic.getNetwork().connect(basic, advanced);
            throw new AssertionError("Mixed-tier banks were allowed to merge");
        } catch (IllegalArgumentException expected) {
            // Expected: tier compatibility is enforced by the graph layer.
        }
    }

    private static void testReplacementEnergyTransfer() {
        BlockPos replacedPos = new BlockPos(0, 64, 0);
        CapacitorBankNode replaced = CapacitorBankNode.create(replacedPos, CapacitorTier.BASIC, 1000);
        CapacitorBankNode survivor = CapacitorBankNode.create(new BlockPos(1, 64, 0), CapacitorTier.BASIC, 1000);
        CapacitorBankNetwork original = replaced.getNetwork().connect(replaced, survivor);
        original.receiveEnergy(replacedPos, null, 1500, false);
        CapacitorBankSavedData saved = new CapacitorBankSavedData();
        saved.registerNetwork(original);

        long replacementShare = original.getEnergyShare(replaced);
        original.removeNode(replaced, true, saved::registerNetwork);
        saved.nodeRemoved(replaced, original);
        saved.storeReplacementEnergy(replacedPos, replacementShare);

        // The replacement may be placed after a restart, so the escrow must survive SavedData serialization.
        CapacitorBankSavedData restored = CapacitorBankSavedData.load(saved.save(new CompoundTag()));
        long carried = restored.claimReplacementEnergy(replacedPos);
        BlockPos zeroEnergyPos = new BlockPos(8, 64, 0);
        saved.storeReplacementEnergy(zeroEnergyPos, 0);
        CapacitorBankSavedData zeroRestored = CapacitorBankSavedData.load(saved.save(new CompoundTag()));
        BlockPos zeroDropPos = new BlockPos(9, 64, 0);
        saved.storeDropEnergy(zeroDropPos, 0);
        CapacitorBankSavedData dropRestored = CapacitorBankSavedData.load(saved.save(new CompoundTag()));
        if (!dropRestored.hasDropEnergy(zeroDropPos) || dropRestored.claimDropEnergy(zeroDropPos) != 0 || dropRestored.hasDropEnergy(zeroDropPos)) {
            throw new AssertionError("Zero-energy drop escrow marker was not persisted");
        }
        if (!zeroRestored.hasReplacementEnergy(zeroEnergyPos) || zeroRestored.claimReplacementEnergy(zeroEnergyPos) != 0 || zeroRestored.hasReplacementEnergy(zeroEnergyPos)) {
            throw new AssertionError("Zero-energy replacement marker was not preserved");
        }
        if (carried != replacementShare || restored.claimReplacementEnergy(replacedPos) != 0) {
            throw new AssertionError("Replacement energy escrow was not exactly-once");
        }

        CapacitorBankNode replacement = CapacitorBankNode.create(replacedPos, CapacitorTier.BASIC, 1000);
        replacement.getNetwork().setTotalEnergyStored(carried);
        CapacitorBankNetwork merged = survivor.getNetwork().connect(survivor, replacement);
        if (merged.getTotalEnergyStored() != 1500) throw new AssertionError("Replacement duplicated or lost energy");
        if (merged.getTotalEnergyStored() > merged.getTotalMaxEnergyStored()) throw new AssertionError("Replacement exceeded network capacity");
    }
    private static void testOverflowItemEnergyRoundTrip() {
        BlockPos bankPos = new BlockPos(0, 64, 0);
        CapacitorBankNode bank = CapacitorBankNode.create(bankPos, CapacitorTier.BASIC, 1000);
        CapacitorBankNetwork network = bank.getNetwork();
        network.importLegacyEnergy(3000); // Simulate legacy/capacity overflow that must travel with the item.
        CapacitorBankSavedData saved = new CapacitorBankSavedData();
        saved.registerNetwork(network);
        long itemShare = network.getEnergyShare(bank);
        if (itemShare != 3000) throw new AssertionError("Item share omitted pending energy");
        long carried = network.removeNode(bank, true, saved::registerNetwork);
        saved.nodeRemoved(bank, network);
        saved.storeDropEnergy(bankPos, carried);
        if (saved.claimDropEnergy(bankPos) != 3000) throw new AssertionError("Final bank drop did not claim full energy escrow");

        CompoundTag itemRoot = new CompoundTag();
        int itemStored = 1000;
        CapacitorBankItemEnergyNbt.setEnergyTag(itemRoot, itemStored, carried - itemStored);
        if (CapacitorBankItemEnergyNbt.getPendingEnergy(itemRoot) != 2000) throw new AssertionError("Item pending-energy tag was not preserved");
        CompoundTag itemEnergy = itemRoot.getCompound("BlockEntityTag").getCompound("Energy");
        if (itemEnergy.getInt("EnergyStored") != 1000 || !itemEnergy.getBoolean("NetworkEnergyPayload")) {
            throw new AssertionError("Legacy item energy key or migration marker changed");
        }

        CapacitorBankNode placed = CapacitorBankNode.create(bankPos, CapacitorTier.BASIC, 1000);
        long legacyTotal = itemEnergy.getInt("EnergyStored") + CapacitorBankItemEnergyNbt.getPendingEnergy(itemRoot);
        placed.importLegacyEnergyOnce(legacyTotal);
        if (placed.getNetwork().getTotalEnergyAccounted() != 3000 || placed.getNetwork().getTotalEnergyStored() != 1000) {
            throw new AssertionError("Placed bank did not restore stored plus pending item energy");
        }
        if (placed.importLegacyEnergyOnce(legacyTotal) || placed.getNetwork().getTotalEnergyAccounted() != 3000) {
            throw new AssertionError("Item energy was imported more than once");
        }
    }

    private static void testNoDropEscrowRestore() {
        BlockPos removedPos = new BlockPos(0, 64, 0);
        BlockPos survivorPos = new BlockPos(1, 64, 0);
        CapacitorBankNode removed = CapacitorBankNode.create(removedPos, CapacitorTier.BASIC, 1000);
        CapacitorBankNode survivor = CapacitorBankNode.create(survivorPos, CapacitorTier.BASIC, 1000);
        CapacitorBankNetwork network = removed.getNetwork().connect(removed, survivor);
        network.receiveEnergy(removedPos, null, 2000, false);
        CapacitorBankSavedData saved = new CapacitorBankSavedData();
        saved.registerNetwork(network);

        long escrow = network.removeNode(removed, true, saved::registerNetwork);
        saved.nodeRemoved(removed, network);
        saved.storeDropEnergy(removedPos, escrow); // No item is produced; the escrow must survive.
        if (escrow != 1000 || !saved.hasDropEnergy(removedPos) || network.getTotalEnergyStored() != 1000) {
            throw new AssertionError("No-drop removal did not preserve its share independently");
        }

        saved = CapacitorBankSavedData.load(saved.save(new CompoundTag()));
        survivor = saved.claimNode(survivorPos);
        long restoredEscrow = saved.claimDropEnergy(removedPos);
        CapacitorBankNode replacement = CapacitorBankNode.create(removedPos, CapacitorTier.BASIC, 1000);
        replacement.setLegacyEnergyImported(true);
        replacement.getNetwork().importLegacyEnergy(restoredEscrow);
        saved.registerNetwork(replacement.getNetwork());
        CapacitorBankNetwork merged = survivor.getNetwork().connect(survivor, replacement, saved::discardNetwork);
        saved.registerNetwork(merged);
        if (merged.getTotalEnergyStored() != 2000 || merged.getTotalMaxEnergyStored() != 2000) {
            throw new AssertionError("A later bank placement did not recover no-drop escrow without duplication");
        }
        if (saved.hasDropEnergy(removedPos)) throw new AssertionError("No-drop escrow marker remained after recovery");
    }
    private static void testTopologySnapshotCacheAfterMerge() {
        CapacitorBankNode first = CapacitorBankNode.create(new BlockPos(0, 64, 0), CapacitorTier.BASIC, 1000);
        CapacitorBankNode second = CapacitorBankNode.create(new BlockPos(1, 64, 0), CapacitorTier.BASIC, 1000);
        CapacitorBankNetwork network = first.getNetwork();
        if (network.positions().size() != 1) throw new AssertionError("Initial topology snapshot was incomplete");
        network = network.connect(first, second);
        List<BlockPos> positions = network.positions();
        if (positions.size() != 2 || !positions.contains(first.getPos()) || !positions.contains(second.getPos())) {
            throw new AssertionError("Union merge left the cached topology snapshot stale");
        }
    }

    private static void testStateOnlySyncPreservesTopology() {
        UUID uuid = UUID.randomUUID();
        List<BlockPos> positions = List.of(new BlockPos(1, 64, 2), new BlockPos(2, 64, 2));
        CapacitorBankManager.clear();
        CapacitorBankManager.acceptChunk(uuid, 4, 1, 100, 2000, 3, 4, 2, 0, 1, positions);
        CapacitorBankManager.CapacitorSyncData initial = CapacitorBankManager.getData(uuid);
        if (initial == null) throw new AssertionError("Initial topology snapshot was not cached");
        CapacitorBankManager.acceptState(uuid, 2, 150, 2000, 5, 6);
        CapacitorBankManager.CapacitorSyncData updated = CapacitorBankManager.getData(uuid);
        if (updated == null || updated.topologyRevision() != 4 || updated.stateRevision() != 2
                || updated.storedEnergy() != 150 || updated.capacity() != 2000
                || updated.added() != 5 || updated.send() != 6 || updated.nodes() != initial.nodes()) {
            throw new AssertionError("State-only sync failed to update metrics while preserving topology");
        }
        CapacitorBankManager.clear();
    }
    private static void testLargePositionPacket() {
        int count = 100_001;
        List<BlockPos> positions = new ArrayList<>(count);
        for (int i = 0; i < count; i++) positions.add(new BlockPos(i * 16, 64, 0));
        int chunkCount = (count + CapacitorBankSyncPacket.MAX_NODES_PER_PACKET - 1)
                / CapacitorBankSyncPacket.MAX_NODES_PER_PACKET;
        UUID uuid = java.util.UUID.randomUUID();
        CapacitorBankSyncPacket.Handler handler = new CapacitorBankSyncPacket.Handler();
        CapacitorBankManager.clear();

        // Deliberately deliver chunks in reverse order to prove assembly does not depend on arrival order.
        for (int chunkIndex = chunkCount - 1; chunkIndex >= 0; chunkIndex--) {
            int start = chunkIndex * CapacitorBankSyncPacket.MAX_NODES_PER_PACKET;
            int end = Math.min(count, start + CapacitorBankSyncPacket.MAX_NODES_PER_PACKET);
            CapacitorBankSyncPacket packet = new CapacitorBankSyncPacket(uuid, 1, 1, 500, count, 2, 3,
                    count, chunkIndex, chunkCount, positions.subList(start, end));
            FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
            handler.toNetwork(packet, buffer);
            if (buffer.readableBytes() > 2 * 1024 * 1024) throw new AssertionError("Chunk exceeded packet budget");
            CapacitorBankSyncPacket decoded = handler.fromNetwork(buffer);
            decoded.applyClientData();
        }
        CapacitorBankManager.CapacitorSyncData data = CapacitorBankManager.getData(uuid);
        if (data == null || data.nodes().size() != count) throw new AssertionError("Chunked sync truncated a 100001-node network");
        if (!data.nodes().get(0).equals(positions.get(0)) || !data.nodes().get(count - 1).equals(positions.get(count - 1))) {
            throw new AssertionError("Chunked sync changed network position order");
        }
        if (data.topologyRevision() != 1 || data.storedEnergy() != 500 || data.capacity() != count) {
            throw new AssertionError("Chunked sync metadata mismatch");
        }
        CapacitorBankManager.clear();
    }
    private static void testLargeSavedTopologyRoundTrip() {
        final int count = 4097;
        CapacitorBankNode first = CapacitorBankNode.create(new BlockPos(0, 64, 0), CapacitorTier.BASIC, 1);
        CapacitorBankNetwork network = first.getNetwork();
        CapacitorBankNode previous = first;
        for (int i = 1; i < count; i++) {
            CapacitorBankNode next = CapacitorBankNode.create(new BlockPos(i * 16, 64, 0), CapacitorTier.BASIC, 1);
            network = next.getNetwork().connect(next, previous);
            previous = next;
        }
        if (network.nodeCount() != count || network.edges().size() != count - 1) throw new AssertionError("Large graph was incomplete");
        if (network.receiveEnergy(first.getPos(), null, count, false) != count) throw new AssertionError("Could not fill large network");
        first.setLegacyEnergyImported(true);

        CapacitorBankSavedData saved = new CapacitorBankSavedData();
        saved.registerNetwork(network);
        CompoundTag encoded = saved.save(new CompoundTag());
        CapacitorBankSavedData restored = CapacitorBankSavedData.load(encoded);
        CapacitorBankNode restoredFirst = restored.claimNode(first.getPos());
        if (restoredFirst == null) throw new AssertionError("First node was not restored");
        CapacitorBankNetwork restoredNetwork = restoredFirst.getNetwork();
        if (restoredNetwork.nodeCount() != count) throw new AssertionError("SavedData truncated >4096 nodes");
        if (restoredNetwork.edges().size() != count - 1) throw new AssertionError("SavedData lost graph edges");
        if (restoredNetwork.getTotalEnergyStored() != count) throw new AssertionError("SavedData lost stored energy");
        if (!restoredFirst.isLegacyEnergyImported()) throw new AssertionError("Legacy import marker was not persisted");
        if (restoredNetwork.positions().size() != count) throw new AssertionError("Position index was not restored");
        if (restoredNetwork.nodes().stream().anyMatch(CapacitorBankNode::hasBlockEntity)) throw new AssertionError("Unloaded nodes were not retained independently of block entities");
        long chunkCount = restoredNetwork.positions().stream().mapToLong(pos -> pos.getX() >> 4).distinct().count();
        if (chunkCount != count) throw new AssertionError("Cross-chunk topology was not restored");
        for (int i = 0; i < 3; i++) {
            restored = CapacitorBankSavedData.load(restored.save(new CompoundTag()));
            CapacitorBankNode repeated = restored.claimNode(first.getPos());
            if (repeated == null || repeated.getNetwork().getTotalEnergyStored() != count || !repeated.isLegacyEnergyImported()) {
                throw new AssertionError("Repeated save/reload changed energy or re-enabled legacy import");
            }
        }
    }
}