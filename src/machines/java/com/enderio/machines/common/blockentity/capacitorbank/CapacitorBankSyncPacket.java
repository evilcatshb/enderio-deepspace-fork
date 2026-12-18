package com.enderio.machines.common.blockentity.capacitorbank;

import com.enderio.core.common.network.Packet;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** A bounded piece of a topology snapshot. Actual networks are not limited to 4096 nodes. */
public final class CapacitorBankSyncPacket implements Packet {
    public static final int MAX_NODES_PER_PACKET = 8192;

    private final UUID uuid;
    private final long topologyRevision;
    private final long stateRevision;
    private final long storedEnergy;
    private final long capacity;
    private final long added;
    private final long send;
    private final int totalNodes;
    private final int chunkIndex;
    private final int chunkCount;
    private final List<BlockPos> nodes;

    public CapacitorBankSyncPacket(UUID uuid, long topologyRevision, long stateRevision, long storedEnergy,
                                   long capacity, long added, long send, int totalNodes, int chunkIndex,
                                   int chunkCount, List<BlockPos> nodes) {
        this.uuid = uuid;
        this.topologyRevision = topologyRevision;
        this.stateRevision = stateRevision;
        this.storedEnergy = storedEnergy;
        this.capacity = capacity;
        this.added = added;
        this.send = send;
        this.totalNodes = totalNodes;
        this.chunkIndex = chunkIndex;
        this.chunkCount = chunkCount;
        this.nodes = List.copyOf(nodes);
    }

    private CapacitorBankSyncPacket(FriendlyByteBuf buf) {
        uuid = buf.readUUID();
        topologyRevision = buf.readVarLong();
        stateRevision = buf.readVarLong();
        storedEnergy = buf.readVarLong();
        capacity = buf.readVarLong();
        added = buf.readVarLong();
        send = buf.readVarLong();
        totalNodes = buf.readVarInt();
        chunkIndex = buf.readVarInt();
        chunkCount = buf.readVarInt();
        int size = buf.readVarInt();
        int expectedChunks = totalNodes < 1 ? 0 : (int) Math.max(1L,
                ((long) totalNodes + MAX_NODES_PER_PACKET - 1L) / MAX_NODES_PER_PACKET);
        long expectedSize = chunkIndex < 0 ? -1 : Math.min(MAX_NODES_PER_PACKET,
                (long) totalNodes - (long) chunkIndex * MAX_NODES_PER_PACKET);
        if (topologyRevision < 0 || stateRevision < 0 || totalNodes < 1 || chunkCount != expectedChunks
                || chunkIndex < 0 || chunkIndex >= chunkCount || size != expectedSize || size < 0
                || size > buf.readableBytes() / 8) {
            throw new IllegalStateException("Invalid capacitor network snapshot chunk " + chunkIndex + "/" + chunkCount
                    + " for " + totalNodes + " nodes and " + buf.readableBytes() + " bytes");
        }
        List<BlockPos> positions = new ArrayList<>(size);
        for (int i = 0; i < size; i++) positions.add(buf.readBlockPos());
        nodes = List.copyOf(positions);
    }

    @Override public boolean isValid(NetworkEvent.Context context) {
        return context.getDirection() == NetworkDirection.PLAY_TO_CLIENT;
    }

    @Override public void handle(NetworkEvent.Context context) {
        applyClientData();
    }

    /** Testable client cache application shared by the packet handler and stress harness. */
    public void applyClientData() {
        CapacitorBankManager.acceptChunk(uuid, topologyRevision, stateRevision, storedEnergy, capacity, added, send,
                totalNodes, chunkIndex, chunkCount, nodes);
    }

    private void write(FriendlyByteBuf buf) {
        buf.writeUUID(uuid);
        buf.writeVarLong(topologyRevision);
        buf.writeVarLong(stateRevision);
        buf.writeVarLong(storedEnergy);
        buf.writeVarLong(capacity);
        buf.writeVarLong(added);
        buf.writeVarLong(send);
        buf.writeVarInt(totalNodes);
        buf.writeVarInt(chunkIndex);
        buf.writeVarInt(chunkCount);
        buf.writeVarInt(nodes.size());
        for (BlockPos pos : nodes) buf.writeBlockPos(pos);
    }

    public static final class Handler extends Packet.PacketHandler<CapacitorBankSyncPacket> {
        @Override public CapacitorBankSyncPacket fromNetwork(FriendlyByteBuf buf) { return new CapacitorBankSyncPacket(buf); }
        @Override public void toNetwork(CapacitorBankSyncPacket packet, FriendlyByteBuf buf) { packet.write(buf); }
        @Override public Optional<NetworkDirection> getDirection() { return Optional.of(NetworkDirection.PLAY_TO_CLIENT); }
    }
}
