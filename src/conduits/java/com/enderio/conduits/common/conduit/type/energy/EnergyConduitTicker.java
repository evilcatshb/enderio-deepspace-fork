package com.enderio.conduits.common.conduit.type.energy;

import com.enderio.api.conduit.ColoredRedstoneProvider;
import com.enderio.api.conduit.ConduitGraph;
import com.enderio.api.conduit.ConduitNode;
import com.enderio.api.conduit.ConduitType;
import com.enderio.conduits.common.conduit.ConduitGraphObject;
import com.enderio.api.conduit.ticker.CapabilityAwareConduitTicker;
import com.enderio.conduits.common.tag.ConduitTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.energy.IEnergyStorage;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public class EnergyConduitTicker extends CapabilityAwareConduitTicker<EnergyConduitData, IEnergyStorage> {

    // A fixed per-source bound keeps work linear in network size, even with many sinks.
    private static final int MAX_INSERT_ATTEMPTS_PER_SOURCE = 16;

    public EnergyConduitTicker() {
    }

    @Override
    public void tickGraph(
        ServerLevel level,
        ConduitType<EnergyConduitData> type,
        List<ConduitNode<EnergyConduitData>> loadedNodes,
        ConduitGraph<EnergyConduitData> graph,
        ColoredRedstoneProvider coloredRedstoneProvider) {

        // Resolve the network's insert endpoints once. The previous implementation
        // repeated getBlockEntity/getCapability for every buffered conduit, producing
        // O(buffered nodes * insert endpoints) capability lookups (often into GTCEu).
        List<IEnergyStorage> bufferInserts = new ArrayList<>();
        for (ConduitNode<EnergyConduitData> node : loadedNodes) {
            for (Direction direction : Direction.values()) {
                if (!node.getIOState(direction).map(ConduitGraphObject.IOState::isInsert).orElse(false)) {
                    continue;
                }
                BlockPos targetPos = node.getPos().relative(direction);
                if (!level.isLoaded(targetPos)) {
                    continue;
                }
                BlockEntity blockEntity = level.getBlockEntity(targetPos);
                if (blockEntity != null) {
                    blockEntity.getCapability(ForgeCapabilities.ENERGY, direction.getOpposite())
                        .resolve().ifPresent(bufferInserts::add);
                }
            }
        }

        super.tickGraph(level, type, loadedNodes, graph, coloredRedstoneProvider);

        for (ConduitNode<EnergyConduitData> node : loadedNodes) {
            EnergyConduitData data = node.getConduitData();
            IEnergyStorage energy = data.getSelfCap().resolve().orElseThrow();
            if (energy.getEnergyStored() == 0) {
                data.setCapacity(500);
                continue;
            }

            int previousStored = energy.getEnergyStored();
            if (!bufferInserts.isEmpty()) {
                extractEnergy(energy, bufferInserts, data.getSelfRotatingIndex(), data::setSelfRotatingIndex);
            }

            if (energy.getEnergyStored() == 0) {
                if (previousStored == energy.getMaxEnergyStored()) {
                    data.setCapacity((int) Math.min(1_000_000_000L, 2L * data.getCapacity()));
                } else if (previousStored < data.getCapacity() / 2) {
                    data.setCapacity(Math.max(500, data.getCapacity() / 2));
                }
            } else {
                data.setCapacity(Math.max(500, energy.getEnergyStored()));
            }
        }
    }

    @Override
    public void tickCapabilityGraph(
        ServerLevel level,
        ConduitType<EnergyConduitData> type,
        List<CapabilityConnection> inserts,
        List<CapabilityConnection> extracts,
        ConduitGraph<EnergyConduitData> graph,
        ColoredRedstoneProvider coloredRedstoneProvider) {

        if (inserts.isEmpty()) {
            return;
        }

        // Resolve the handler references into one reusable per-tick list rather than
        // allocating a mapped list for every source conduit.
        List<IEnergyStorage> insertHandlers = new ArrayList<>(inserts.size());
        for (CapabilityConnection insert : inserts) {
            insertHandlers.add(insert.capability);
        }

        // Each source gets a bounded, rotating slice of sinks per tick. This prevents
        // the old extract-by-every-insert nested loop from growing quadratically.
        for (CapabilityConnection extract : extracts) {
            EnergyConduitData.EnergySidedData sided = extract.data.castTo(EnergyConduitData.class).compute(extract.direction);
            extractEnergy(extract.capability, insertHandlers, sided.rotatingIndex, next -> sided.rotatingIndex = next);
        }
    }

    /**
     * Binary compatibility hook required by KubeJS-EnderIO 0.6.0.
     *
     * Keep this exact private method name and descriptor: its Mixin redirects ordinal 0
     * of IEnergyStorage.extractEnergy(IZ)I inside this method to enforce custom FE/t.
     * The first simulated extraction must therefore remain in this method.
     */
    private void extractEnergy(
        IEnergyStorage source,
        List<IEnergyStorage> sinks,
        int startingIndex,
        Consumer<Integer> cursorCallback
    ) {
        if (sinks.isEmpty()) {
            return;
        }

        int start = Math.floorMod(startingIndex, sinks.size());
        int available = source.extractEnergy(Integer.MAX_VALUE, true);
        if (available <= 0) {
            return;
        }

        int attempts = Math.min(MAX_INSERT_ATTEMPTS_PER_SOURCE, sinks.size());
        for (int offset = 0; offset < attempts && available > 0; offset++) {
            int index = (start + offset) % sinks.size();
            IEnergyStorage sink = sinks.get(index);
            int accepted = sink.receiveEnergy(available, false);
            if (accepted > 0) {
                source.extractEnergy(accepted, false);
                available -= accepted;
            }
            cursorCallback.accept((index + 1) % sinks.size());
        }
    }

    /** Test adapter for the same runtime transfer implementation and scheduling bound. */
    static int transferEnergyBounded(IEnergyStorage source, List<IEnergyStorage> sinks, int startingIndex) {
        final int[] next = { sinks.isEmpty() ? 0 : Math.floorMod(startingIndex, sinks.size()) };
        new EnergyConduitTicker().extractEnergy(source, sinks, startingIndex, value -> next[0] = value);
        return next[0];
    }

    /**
     * This ensures consistent behaviour for FE/t caps and more.
     * @return how often the conduit should tick. 1 is every tick, 5 is every 5th tick, so 4 times a second
     */
    @Override
    public int getTickRate() {
        return 1;
    }

    @Override
    public Capability<IEnergyStorage> getCapability() {
        return ForgeCapabilities.ENERGY;
    }

    @Override
    public boolean canConnectTo(Level level, BlockPos conduitPos, Direction direction) {
        return super.canConnectTo(level, conduitPos, direction) && !level.getBlockState(conduitPos.relative(direction)).is(ConduitTags.Blocks.ENERGY_CABLE);
    }
}
