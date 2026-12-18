package com.enderio.machines.common.blockentity.capacitorbank;

import com.enderio.api.io.IIOConfig;
import com.enderio.api.io.energy.EnergyIOMode;
import com.enderio.machines.common.io.energy.ILargeMachineEnergyStorage;
import com.enderio.machines.common.io.energy.MachineEnergyStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.function.Supplier;

/** Forge capability adapter; shared energy belongs to the bank network, not each block entity. */
public final class CapacitorBankEnergyStorage extends MachineEnergyStorage implements ILargeMachineEnergyStorage {
    private final Supplier<CapacitorBankNetwork> network;
    private final Supplier<BlockPos> position;
    private final EnumMap<Direction, LazyOptional<IEnergyStorage>> sideCache = new EnumMap<>(Direction.class);
    private LazyOptional<IEnergyStorage> selfCache = LazyOptional.empty();

    public CapacitorBankEnergyStorage(IIOConfig config, EnergyIOMode ioMode, Supplier<Integer> capacity,
                                      Supplier<Integer> usageRate, Supplier<CapacitorBankNetwork> network,
                                      Supplier<BlockPos> position) {
        super(config, ioMode, capacity, usageRate);
        this.network = network;
        this.position = position;
    }

    @Nullable private CapacitorBankNetwork network() { return network.get(); }
    @Override public int getEnergyStored() { return (int) Math.min(Integer.MAX_VALUE, getLargeEnergyStored()); }
    @Override public long getLargeEnergyStored() { CapacitorBankNetwork current = network(); return current == null ? 0 : current.getTotalEnergyStored(); }
    @Override public int getMaxEnergyStored() { return (int) Math.min(Integer.MAX_VALUE, getLargeMaxEnergyStored()); }
    @Override public long getLargeMaxEnergyStored() { CapacitorBankNetwork current = network(); return current == null ? 0 : current.getTotalMaxEnergyStored(); }

    @Override public void setEnergyStored(int energy) {
        CapacitorBankNetwork current = network();
        if (current != null) current.setTotalEnergyStored(Math.max(0, energy));
    }

    @Override public int addEnergy(int energy) { return addEnergy(energy, false); }
    @Override public int addEnergy(int energy, boolean simulate) {
        CapacitorBankNetwork current = network();
        return current == null ? 0 : current.receiveEnergy(position.get(), null, Math.max(0, energy), simulate);
    }

    @Override public int takeEnergy(int energy) { return takeEnergy(energy, null); }
    @Override public int takeEnergy(int energy, @Nullable Direction side) {
        CapacitorBankNetwork current = network();
        return current == null ? 0 : current.extractEnergy(position.get(), side, Math.max(0, energy), false);
    }

    @Override public int receiveEnergy(int maxReceive, boolean simulate) {
        return receiveEnergyFromSide(maxReceive, simulate, null);
    }

    @Override public int extractEnergy(int maxExtract, boolean simulate) {
        if (!canExtract() || maxExtract <= 0) return 0;
        CapacitorBankNetwork current = network();
        return current == null ? 0 : current.extractEnergy(position.get(), null, maxExtract, simulate);
    }

    private int receiveEnergyFromSide(int maxReceive, boolean simulate, @Nullable Direction side) {
        if (!canReceive() || maxReceive <= 0) return 0;
        long rate = Math.max(0L, (long) getMaxEnergyUse() * 2L);
        int limited = (int) Math.min(maxReceive, Math.min(Integer.MAX_VALUE, rate));
        CapacitorBankNetwork current = network();
        return current == null ? 0 : current.receiveEnergy(position.get(), side, limited, simulate);
    }

    private int extractEnergyFromSide(int maxExtract, boolean simulate, Direction side) {
        if (!canExtract() || maxExtract <= 0) return 0;
        CapacitorBankNetwork current = network();
        return current == null ? 0 : current.extractEnergy(position.get(), side, maxExtract, simulate);
    }

    @Override public LazyOptional<IEnergyStorage> getCapability(@Nullable Direction side) {
        if (side == null) {
            if (!selfCache.isPresent()) selfCache = LazyOptional.of(() -> this);
            return selfCache;
        }
        if (!getConfig().getMode(side).canConnect()) return LazyOptional.empty();
        return sideCache.computeIfAbsent(side, direction -> LazyOptional.of(() -> new Sided(direction)));
    }

    @Override public void invalidateSide(@Nullable Direction side) {
        super.invalidateSide(side);
        if (side == null) {
            selfCache.invalidate();
        } else {
            LazyOptional<IEnergyStorage> optional = sideCache.remove(side);
            if (optional != null) optional.invalidate();
        }
    }

    @Override public void invalidateCaps() {
        super.invalidateCaps();
        sideCache.values().forEach(LazyOptional::invalidate);
        sideCache.clear();
        selfCache.invalidate();
    }

    private final class Sided implements IEnergyStorage {
        private final Direction side;
        private Sided(Direction side) { this.side = side; }
        @Override public int getEnergyStored() { return CapacitorBankEnergyStorage.this.getEnergyStored(); }
        @Override public int getMaxEnergyStored() { return CapacitorBankEnergyStorage.this.getMaxEnergyStored(); }
        @Override public boolean canReceive() {
            return (!getIOMode().respectIOConfig() || getConfig().getMode(side).canInput())
                    && CapacitorBankEnergyStorage.this.canReceive();
        }
        @Override public boolean canExtract() {
            return (!getIOMode().respectIOConfig() || getConfig().getMode(side).canOutput())
                    && CapacitorBankEnergyStorage.this.canExtract();
        }
        @Override public int receiveEnergy(int maxReceive, boolean simulate) {
            return canReceive() ? receiveEnergyFromSide(maxReceive, simulate, side) : 0;
        }
        @Override public int extractEnergy(int maxExtract, boolean simulate) {
            return canExtract() ? extractEnergyFromSide(maxExtract, simulate, side) : 0;
        }
    }
}