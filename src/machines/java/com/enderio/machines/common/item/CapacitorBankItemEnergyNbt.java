package com.enderio.machines.common.item;

import com.enderio.core.CoreNBTKeys;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/** NBT-only helpers for capacitor-bank item energy, kept separate from BlockItem initialization. */
public final class CapacitorBankItemEnergyNbt {
    private CapacitorBankItemEnergyNbt() {}

    public static void setEnergyTag(CompoundTag itemRoot, int storedEnergy, long pendingEnergy) {
        CompoundTag blockEntityTag = itemRoot.getCompound("BlockEntityTag");
        CompoundTag energyTag = blockEntityTag.getCompound(CoreNBTKeys.ENERGY);
        energyTag.putInt(CoreNBTKeys.ENERGY_STORED, Math.max(0, storedEnergy));
        energyTag.putBoolean("NetworkEnergyPayload", true);
        if (pendingEnergy > 0) energyTag.putLong("PendingEnergy", pendingEnergy);
        else energyTag.remove("PendingEnergy");
        blockEntityTag.put(CoreNBTKeys.ENERGY, energyTag);
        itemRoot.put("BlockEntityTag", blockEntityTag);
        itemRoot.remove(CoreNBTKeys.ENERGY);
    }

    public static LegacyEnergy readLegacyEnergy(CompoundTag itemOrBlockEntityRoot) {
        CompoundTag source = itemOrBlockEntityRoot;
        if (source.contains("BlockEntityTag", Tag.TAG_COMPOUND)
                && source.getCompound("BlockEntityTag").contains(CoreNBTKeys.ENERGY, Tag.TAG_COMPOUND)) {
            source = source.getCompound("BlockEntityTag");
        }
        if (!source.contains(CoreNBTKeys.ENERGY, Tag.TAG_COMPOUND)) return new LegacyEnergy(0, 0, false);
        CompoundTag energy = source.getCompound(CoreNBTKeys.ENERGY);
        return new LegacyEnergy(Math.max(0, energy.getInt(CoreNBTKeys.ENERGY_STORED)),
                Math.max(0, energy.getLong("PendingEnergy")), energy.getBoolean("NetworkEnergyPayload"));
    }

    public static long getPendingEnergy(CompoundTag itemRoot) {
        return readLegacyEnergy(itemRoot).pendingEnergy();
    }
    public record LegacyEnergy(long storedEnergy, long pendingEnergy, boolean networkPayload) {}
}
