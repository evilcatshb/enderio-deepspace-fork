package com.enderio.core.common.network.slot;

import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;

import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class UUIDNetworkDataSlot extends NetworkDataSlot<UUID> {
    public UUIDNetworkDataSlot(Supplier<UUID> getter, Consumer<UUID> setter) { super(getter, setter); }
    @Override public Tag serializeValueNBT(UUID value) { return StringTag.valueOf(value.toString()); }
    @Override protected UUID valueFromNBT(Tag tag) {
        if (tag instanceof StringTag stringTag) return UUID.fromString(stringTag.getAsString());
        throw new IllegalStateException("Invalid UUID tag was passed over the network.");
    }
    @Override public void toBuffer(FriendlyByteBuf buf, UUID value) { buf.writeUUID(value); }
    @Override public UUID valueFromBuffer(FriendlyByteBuf buf) {
        try { return buf.readUUID(); }
        catch (Exception exception) { throw new IllegalStateException("Invalid UUID buffer was passed over the network.", exception); }
    }
}