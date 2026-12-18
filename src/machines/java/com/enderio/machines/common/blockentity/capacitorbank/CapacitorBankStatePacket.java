package com.enderio.machines.common.blockentity.capacitorbank;

import com.enderio.core.common.network.Packet;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.Optional;
import java.util.UUID;

/** Small periodic energy/state update; topology is sent separately and only when it changes. */
public final class CapacitorBankStatePacket implements Packet {
    private final UUID uuid;
    private final long stateRevision;
    private final long storedEnergy;
    private final long capacity;
    private final long added;
    private final long send;

    public CapacitorBankStatePacket(UUID uuid, long stateRevision, long storedEnergy, long capacity, long added, long send) {
        this.uuid = uuid;
        this.stateRevision = stateRevision;
        this.storedEnergy = storedEnergy;
        this.capacity = capacity;
        this.added = added;
        this.send = send;
    }

    private CapacitorBankStatePacket(FriendlyByteBuf buf) {
        uuid = buf.readUUID();
        stateRevision = buf.readVarLong();
        storedEnergy = buf.readVarLong();
        capacity = buf.readVarLong();
        added = buf.readVarLong();
        send = buf.readVarLong();
        if (stateRevision < 0 || storedEnergy < 0 || capacity < 0 || storedEnergy > capacity) {
            throw new IllegalStateException("Invalid capacitor-bank state update");
        }
    }

    @Override public boolean isValid(NetworkEvent.Context context) {
        return context.getDirection() == NetworkDirection.PLAY_TO_CLIENT;
    }

    @Override public void handle(NetworkEvent.Context context) {
        CapacitorBankManager.acceptState(uuid, stateRevision, storedEnergy, capacity, added, send);
    }

    private void write(FriendlyByteBuf buf) {
        buf.writeUUID(uuid);
        buf.writeVarLong(stateRevision);
        buf.writeVarLong(storedEnergy);
        buf.writeVarLong(capacity);
        buf.writeVarLong(added);
        buf.writeVarLong(send);
    }

    public static final class Handler extends Packet.PacketHandler<CapacitorBankStatePacket> {
        @Override public CapacitorBankStatePacket fromNetwork(FriendlyByteBuf buf) { return new CapacitorBankStatePacket(buf); }
        @Override public void toNetwork(CapacitorBankStatePacket packet, FriendlyByteBuf buf) { packet.write(buf); }
        @Override public Optional<NetworkDirection> getDirection() { return Optional.of(NetworkDirection.PLAY_TO_CLIENT); }
    }
}
