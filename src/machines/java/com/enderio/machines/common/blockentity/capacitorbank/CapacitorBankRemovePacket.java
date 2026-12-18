package com.enderio.machines.common.blockentity.capacitorbank;

import com.enderio.core.common.network.Packet;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.Optional;
import java.util.UUID;

public final class CapacitorBankRemovePacket implements Packet {
    private final UUID uuid;
    public CapacitorBankRemovePacket(UUID uuid) { this.uuid = uuid; }
    private CapacitorBankRemovePacket(FriendlyByteBuf buf) { uuid = buf.readUUID(); }
    @Override public boolean isValid(NetworkEvent.Context context) { return context.getDirection() == NetworkDirection.PLAY_TO_CLIENT; }
    @Override public void handle(NetworkEvent.Context context) { CapacitorBankManager.removeData(uuid); }
    private void write(FriendlyByteBuf buf) { buf.writeUUID(uuid); }

    public static final class Handler extends Packet.PacketHandler<CapacitorBankRemovePacket> {
        @Override public CapacitorBankRemovePacket fromNetwork(FriendlyByteBuf buf) { return new CapacitorBankRemovePacket(buf); }
        @Override public void toNetwork(CapacitorBankRemovePacket packet, FriendlyByteBuf buf) { packet.write(buf); }
        @Override public Optional<NetworkDirection> getDirection() { return Optional.of(NetworkDirection.PLAY_TO_CLIENT); }
    }
}