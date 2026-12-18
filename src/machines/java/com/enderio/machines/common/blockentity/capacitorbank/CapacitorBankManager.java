package com.enderio.machines.common.blockentity.capacitorbank;

import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Client-side cache populated by topology snapshots and small state-only updates. */
public final class CapacitorBankManager {
    private static final Map<UUID, CapacitorSyncData> DATA = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingSync> PENDING = new LinkedHashMap<>();
    private static final int MAX_PENDING_NETWORKS = 16;
    private static final int MAX_PENDING_NODES = 1_000_000;
    private static final long PENDING_TTL_NANOS = 30_000_000_000L;

    private CapacitorBankManager() {}

    public static synchronized void acceptChunk(UUID uuid, long topologyRevision, long stateRevision,
                                                long storedEnergy, long capacity, long added, long send,
                                                int totalNodes, int chunkIndex, int chunkCount, List<BlockPos> nodes) {
        prunePending();
        if (totalNodes < 1 || totalNodes > MAX_PENDING_NODES || chunkCount < 1 || chunkIndex < 0 || chunkIndex >= chunkCount) return;
        int expectedChunks = (int) Math.max(1L, ((long) totalNodes + CapacitorBankSyncPacket.MAX_NODES_PER_PACKET - 1L)
                / CapacitorBankSyncPacket.MAX_NODES_PER_PACKET);
        if (chunkCount != expectedChunks) return;
        long expectedLong = Math.min(CapacitorBankSyncPacket.MAX_NODES_PER_PACKET,
                (long) totalNodes - (long) chunkIndex * CapacitorBankSyncPacket.MAX_NODES_PER_PACKET);
        if (expectedLong < 0 || nodes.size() != (int) expectedLong) return;

        CapacitorSyncData complete = DATA.get(uuid);
        if (complete != null && topologyRevision <= complete.topologyRevision()) return;

        PendingSync pending = PENDING.get(uuid);
        if (pending == null || topologyRevision > pending.topologyRevision) {
            if (pending != null) PENDING.remove(uuid);
            makePendingRoom(totalNodes);
            pending = new PendingSync(topologyRevision, stateRevision, storedEnergy, capacity, added, send, totalNodes, chunkCount);
            PENDING.put(uuid, pending);
        } else if (topologyRevision < pending.topologyRevision) {
            return;
        } else if (!pending.matches(stateRevision, storedEnergy, capacity, added, send, totalNodes, chunkCount)) {
            PENDING.remove(uuid);
            return;
        }

        pending.chunks.putIfAbsent(chunkIndex, List.copyOf(nodes));
        if (pending.chunks.size() != chunkCount) return;

        List<BlockPos> combined = new ArrayList<>(totalNodes);
        for (int i = 0; i < chunkCount; i++) {
            List<BlockPos> chunk = pending.chunks.get(i);
            if (chunk == null) return;
            combined.addAll(chunk);
        }
        PENDING.remove(uuid);
        if (combined.size() != totalNodes) return;
        DATA.put(uuid, new CapacitorSyncData(topologyRevision, stateRevision, storedEnergy, capacity, added, send, List.copyOf(combined)));
    }

    /** State packets never allocate or rebuild the potentially very large position list. */
    public static void acceptState(UUID uuid, long stateRevision, long storedEnergy, long capacity, long added, long send) {
        DATA.computeIfPresent(uuid, (key, current) -> stateRevision <= current.stateRevision() ? current
                : new CapacitorSyncData(current.topologyRevision(), stateRevision, storedEnergy, capacity, added, send, current.nodes()));
    }

    private static void prunePending() {
        long now = System.nanoTime();
        PENDING.entrySet().removeIf(entry -> now - entry.getValue().createdAtNanos > PENDING_TTL_NANOS);
    }

    private static void makePendingRoom(int requestedNodes) {
        while (!PENDING.isEmpty() && (PENDING.size() >= MAX_PENDING_NETWORKS || pendingNodeCount() + requestedNodes > MAX_PENDING_NODES)) {
            UUID oldest = PENDING.keySet().iterator().next();
            PENDING.remove(oldest);
        }
    }

    private static long pendingNodeCount() {
        long count = 0;
        for (PendingSync pending : PENDING.values()) count += pending.totalNodes;
        return count;
    }

    public static synchronized void removeData(UUID uuid) { DATA.remove(uuid); PENDING.remove(uuid); }
    public static CapacitorSyncData getData(UUID uuid) { return DATA.get(uuid); }
    public static synchronized void clear() { DATA.clear(); PENDING.clear(); }

    public record CapacitorSyncData(long topologyRevision, long stateRevision, long storedEnergy, long capacity,
                                    long added, long send, List<BlockPos> nodes) {}

    private static final class PendingSync {
        private final long topologyRevision;
        private final long stateRevision;
        private final long storedEnergy;
        private final long capacity;
        private final long added;
        private final long send;
        private final int totalNodes;
        private final int chunkCount;
        private final long createdAtNanos = System.nanoTime();
        private final Map<Integer, List<BlockPos>> chunks = new HashMap<>();

        private PendingSync(long topologyRevision, long stateRevision, long storedEnergy, long capacity,
                            long added, long send, int totalNodes, int chunkCount) {
            this.topologyRevision = topologyRevision;
            this.stateRevision = stateRevision;
            this.storedEnergy = storedEnergy;
            this.capacity = capacity;
            this.added = added;
            this.send = send;
            this.totalNodes = totalNodes;
            this.chunkCount = chunkCount;
        }

        private boolean matches(long stateRevision, long storedEnergy, long capacity, long added, long send,
                                int totalNodes, int chunkCount) {
            return this.stateRevision == stateRevision && this.storedEnergy == storedEnergy
                    && this.capacity == capacity && this.added == added && this.send == send
                    && this.totalNodes == totalNodes && this.chunkCount == chunkCount;
        }
    }
}
