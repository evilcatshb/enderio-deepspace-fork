package com.enderio.machines.common.blockentity.capacitorbank;

import com.enderio.core.common.network.Packet;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.Optional;
import java.util.UUID;

/** Client request for a full topology snapshot when it first encounters a network UUID. */
public final class CapacitorBankRequestPacket implements Packet {
    private final UUID uuid;

    public CapacitorBankRequestPacket(UUID uuid) { this.uuid = uuid; }
    private CapacitorBankRequestPacket(FriendlyByteBuf buf) { this.uuid = buf.readUUID(); }

    @Override public boolean isValid(NetworkEvent.Context context) {
        return context.getDirection() == NetworkDirection.PLAY_TO_SERVER && context.getSender() != null;
    }

    @Override public void handle(NetworkEvent.Context context) {
        ServerPlayer player = context.getSender();
        if (player == null) return;
        CapacitorBankNetwork network = CapacitorBankSavedData.get(player.serverLevel()).findNetwork(uuid);
        if (network != null && network.isValid() && !network.isEmpty()) network.sendSnapshotToPlayer(player);
    }

    private void write(FriendlyByteBuf buf) { buf.writeUUID(uuid); }

    public static final class Handler extends Packet.PacketHandler<CapacitorBankRequestPacket> {
        @Override public CapacitorBankRequestPacket fromNetwork(FriendlyByteBuf buf) { return new CapacitorBankRequestPacket(buf); }
        @Override public void toNetwork(CapacitorBankRequestPacket packet, FriendlyByteBuf buf) { packet.write(buf); }
        @Override public Optional<NetworkDirection> getDirection() { return Optional.of(NetworkDirection.PLAY_TO_SERVER); }
    }
}
