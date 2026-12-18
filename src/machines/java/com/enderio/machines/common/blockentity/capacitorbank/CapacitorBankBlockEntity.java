package com.enderio.machines.common.blockentity.capacitorbank;

import com.enderio.api.capacitor.FixedScalable;
import com.enderio.api.io.IIOConfig;
import com.enderio.api.io.energy.EnergyIOMode;
import com.enderio.api.misc.RedstoneControl;
import com.enderio.base.common.tag.EIOTags;
import com.enderio.core.common.network.CoreNetwork;
import com.enderio.core.common.network.slot.NBTSerializingNetworkDataSlot;
import com.enderio.core.common.network.slot.NetworkDataSlot;
import com.enderio.core.common.network.slot.UUIDNetworkDataSlot;
import com.enderio.machines.common.MachineNBTKeys;
import com.enderio.machines.common.blockentity.base.MultiConfigurable;
import com.enderio.machines.common.blockentity.base.PoweredMachineBlockEntity;
import com.enderio.machines.common.blockentity.multienergy.ICapacityTier;
import com.enderio.machines.common.io.energy.ILargeMachineEnergyStorage;
import com.enderio.machines.common.io.energy.IMachineEnergyStorage;
import com.enderio.machines.common.io.energy.MachineEnergyStorage;
import com.enderio.machines.common.item.CapacitorBankItemEnergyNbt;
import com.enderio.machines.common.menu.CapacitorBankMenu;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import net.minecraftforge.energy.IEnergyStorage;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Optional;

public class CapacitorBankBlockEntity extends PoweredMachineBlockEntity implements MultiConfigurable {

    public final ICapacityTier tier;

    private CapacitorBankNode node;
    private long pendingDropEnergy = -1;
    private boolean pendingDropEnergyConsumed;
    private long legacyEnergy;
    private long legacyPendingEnergy;
    private boolean legacyItemEnergyPayload;

    public static final int AVERAGE_IO_OVER_X_TICKS = 10;
    private UUID clientNetworkId = new UUID(0, 0);

    private static final String DISPLAY_MODES = "displaymodes";

    private final Map<Direction, DisplayMode> displayModes = Util.make(() -> {
       Map<Direction, DisplayMode> map = new EnumMap<>(Direction.class);
       for (Direction direction: new Direction[] {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST}) {
           map.put(direction, DisplayMode.NONE);
       }

       return map;
    });

    public CapacitorBankBlockEntity(BlockEntityType<?> type, BlockPos worldPosition, BlockState blockState, ICapacityTier tier) {
        super(EnergyIOMode.Both, new FixedScalable(tier::getStorageCapacity), new FixedScalable(tier::getStorageCapacity), type, worldPosition, blockState);
        this.tier = tier;
        this.node = new CapacitorBankNode(this);
        addDataSlot(new NBTSerializingNetworkDataSlot<>(() -> displayModes, modes -> saveDisplayModes(), (modes, nbt) -> loadDisplayModes(nbt), (modes, friendlyByteBuf) -> friendlyByteBuf.writeNbt(saveDisplayModes()), friendlyByteBuf -> {
            CompoundTag tag = friendlyByteBuf.readNbt();
            loadDisplayModes(tag);
            return displayModes;
        } ));
    }

    @Override
    public NetworkDataSlot<?> createEnergyDataSlot() {
        return new UUIDNetworkDataSlot(() -> node == null || !node.isValid() ? new UUID(0, 0) : node.getNetwork().getUuid(), uuid -> {
            clientNetworkId = uuid;
            ClientEnergyStorage storage = new ClientEnergyStorage();
            clientEnergyStorage = storage;
            storage.requestSnapshot();
        });
    }

    private final class ClientEnergyStorage implements IMachineEnergyStorage, ILargeMachineEnergyStorage {
        private long lastSnapshotRequestNanos;
        private void requestSnapshot() {
            if (clientNetworkId.equals(new UUID(0, 0)) || level == null || !level.isClientSide) return;
            long now = System.nanoTime();
            if (now - lastSnapshotRequestNanos < 5_000_000_000L) return;
            lastSnapshotRequestNanos = now;
            CoreNetwork.sendToServer(new CapacitorBankRequestPacket(clientNetworkId));
        }
        private CapacitorBankManager.CapacitorSyncData data() {
            CapacitorBankManager.CapacitorSyncData data = CapacitorBankManager.getData(clientNetworkId);
            if (data == null) requestSnapshot();
            return data;
        }
        @Override public long getLargeEnergyStored() { var data = data(); return data == null ? 0 : data.storedEnergy(); }
        @Override public long getLargeMaxEnergyStored() { var data = data(); return data == null ? 0 : data.capacity(); }
        @Override public int getEnergyStored() { return (int) Math.min(Integer.MAX_VALUE, getLargeEnergyStored()); }
        @Override public int getMaxEnergyStored() { return (int) Math.min(Integer.MAX_VALUE, getLargeMaxEnergyStored()); }
        @Override public void setEnergyStored(int energy) {}
        @Override public int addEnergy(int energy) { return 0; }
        @Override public int addEnergy(int energy, boolean simulate) { return 0; }
        @Override public int takeEnergy(int energy) { return 0; }
        @Override public int consumeEnergy(int energy, boolean simulate) { return 0; }
        @Override public int getMaxEnergyUse() { return tier.getStorageCapacity(); }
        @Override public IIOConfig getConfig() { return getIOConfig(); }
        @Override public EnergyIOMode getIOMode() { return EnergyIOMode.Both; }
        @Override public boolean canReceive() { return false; }
        @Override public boolean canExtract() { return false; }
        @Override public int receiveEnergy(int maxReceive, boolean simulate) { return 0; }
        @Override public int extractEnergy(int maxExtract, boolean simulate) { return 0; }
    }
    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int pContainerId, Inventory pPlayerInventory, Player pPlayer) {
        return new CapacitorBankMenu(this, pPlayerInventory, pContainerId);
    }

    @Override
    public @Nullable MachineEnergyStorage createExposedEnergyStorage() {
        return new CapacitorBankEnergyStorage(getIOConfig(), EnergyIOMode.Both, () -> tier.getStorageCapacity(), () -> tier.getStorageCapacity(), () -> node == null || !node.isValid() ? null : node.getNetwork(), this::getBlockPos);
    }

    @Override protected void pushEnergy() { /* Network tick owns distribution for the entire bank graph. */ }

@Override
    protected boolean isActive() {
        return true;
    }

@Override
    public void saveAdditional(CompoundTag pTag) {
        super.saveAdditional(pTag);
        pTag.put(DISPLAY_MODES, saveDisplayModes());
        if (pendingDropEnergy >= 0) {
            long itemEnergy = pendingDropEnergy;
            if (!pendingDropEnergyConsumed) {
                if (level instanceof ServerLevel serverLevel) {
                    CapacitorBankSavedData savedData = CapacitorBankSavedData.get(serverLevel);
                    itemEnergy = savedData.hasDropEnergy(worldPosition) ? savedData.claimDropEnergy(worldPosition) : 0;
                }
                pendingDropEnergyConsumed = true;
            } else {
                itemEnergy = 0;
            }
            long storedForItem = Math.min(tier.getStorageCapacity(), itemEnergy);
            long pendingForItem = Math.max(0, itemEnergy - storedForItem);
            CompoundTag energyTag = new CompoundTag();
            energyTag.putInt("EnergyStored", (int) storedForItem);
            energyTag.putBoolean("NetworkEnergyPayload", true);
            if (pendingForItem > 0) energyTag.putLong("PendingEnergy", pendingForItem);
            pTag.put(MachineNBTKeys.ENERGY, energyTag);
        } else {
            // Keep the original legacy value as a crash-recovery source until SavedData has
            // persisted the imported node marker. A saved network skips this copy on reload;
            // if SavedData was not written before a crash, the block entity can re-import it.
            CompoundTag energyTag = pTag.getCompound(MachineNBTKeys.ENERGY);
            energyTag.putInt("EnergyStored", (int) Math.min(Integer.MAX_VALUE, legacyEnergy));
            if (legacyPendingEnergy > 0) energyTag.putLong("PendingEnergy", legacyPendingEnergy);
            else energyTag.remove("PendingEnergy");
            if (legacyItemEnergyPayload) energyTag.putBoolean("NetworkEnergyPayload", true);
            else energyTag.remove("NetworkEnergyPayload");
            pTag.put(MachineNBTKeys.ENERGY, energyTag);
        }
    }

    private static long saturatedAdd(long first, long second) {
        if (second > 0 && first > Long.MAX_VALUE - second) return Long.MAX_VALUE;
        return Math.max(0, first + second);
    }

    public CompoundTag saveDisplayModes() {
        CompoundTag nbt = new CompoundTag();
        for (var entry : displayModes.entrySet()) {
            nbt.putInt(entry.getKey().getName(), entry.getValue().ordinal());
        }

        return nbt;
    }

    @Override
    public void load(CompoundTag pTag) {
        super.load(pTag);
        CapacitorBankItemEnergyNbt.LegacyEnergy legacy = CapacitorBankItemEnergyNbt.readLegacyEnergy(pTag);
        legacyEnergy = legacy.storedEnergy();
        legacyPendingEnergy = legacy.pendingEnergy();
        legacyItemEnergyPayload = legacy.networkPayload();
        if (pTag.contains(DISPLAY_MODES, Tag.TAG_COMPOUND)) {
            loadDisplayModes(pTag.getCompound(DISPLAY_MODES));
        }
    }

    public void loadDisplayModes(CompoundTag nbt) {
        displayModes.clear();
        for (String key : nbt.getAllKeys()) {
            @Nullable
            Direction dir = Direction.byName(key);
            if (dir != null) {
                displayModes.put(dir, DisplayMode.values()[nbt.getInt(key)]);
            }
        }
    }

    @Override
    protected boolean shouldPushEnergyTo(Direction direction) {
        if (node == null || !node.isValid()) return true;
        if (level.getBlockEntity(worldPosition.relative(direction)) instanceof CapacitorBankBlockEntity bank
                && bank.node != null && bank.node.isValid()) {
            return bank.node.getNetwork() != node.getNetwork();
        }
        return true;
    }

    /** Prepare the energy payload before vanilla serializes this block entity into its dropped item. */
    public void prepareDropEnergy() {
        removeNode(true);
    }

    @Override
    public InteractionResult onWrenched(@Nullable Player player, @Nullable Direction side) {
        // The wrench path creates drops before it calls playerWillDestroy/removeBlock.
        if (player != null && level instanceof ServerLevel && player.isSecondaryUseActive()) {
            prepareDropEnergy();
        }
        return super.onWrenched(player, side);
    }
    /** Called only for actual block removal. Chunk unload merely detaches the live block entity. */
    /** Removal without an item drop: keep all energy in the surviving network's stored/pending ledger. */
    public void removeNode() {
        removeNode(false);
    }

    private void removeNode(boolean carryEnergyInItem) {
        if (!(level instanceof ServerLevel serverLevel) || node == null || !node.isValid()) return;
        CapacitorBankSavedData savedData = CapacitorBankSavedData.get(serverLevel);
        CapacitorBankNetwork network = node.getNetwork();
        long removedEnergy = network.removeNode(node, carryEnergyInItem, savedData::registerNetwork);
        savedData.nodeRemoved(node, network, serverLevel);
        if (carryEnergyInItem) {
            pendingDropEnergy = removedEnergy;
            savedData.storeDropEnergy(worldPosition, removedEnergy);
        } else {
            pendingDropEnergy = -1;
        }
    }

    /** Preserve the removed bank share for a replacement capacitor bank at the same position. */
    public void removeNodeForReplacement() {
        if (!(level instanceof ServerLevel serverLevel) || node == null || !node.isValid()) return;
        CapacitorBankSavedData savedData = CapacitorBankSavedData.get(serverLevel);
        CapacitorBankNetwork network = node.getNetwork();
        long replacementShare = network.getEnergyShare(node);
        network.removeNode(node, true, savedData::registerNetwork);
        savedData.nodeRemoved(node, network, serverLevel);
        savedData.storeReplacementEnergy(worldPosition, replacementShare);
    }
    @Override
    public void setRemoved() {
        if (node != null) node.detach(this);
        super.setRemoved();
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (!(level instanceof ServerLevel serverLevel)) return;

        CapacitorBankSavedData savedData = CapacitorBankSavedData.get(serverLevel);
        CapacitorBankNode savedNode = savedData.claimNode(worldPosition);
        boolean restoredNetworkNode = savedNode != null && savedNode.getTier() == (CapacitorTier) tier;
        if (restoredNetworkNode) {
            if (node != null && node.isValid()) node.getNetwork().remove(node);
            node = savedNode;
            node.attach(this);
        } else if (savedNode != null) {
            CapacitorBankNetwork oldNetwork = savedNode.getNetwork();
            long replacementShare = oldNetwork.getEnergyShare(savedNode);
            oldNetwork.removeNode(savedNode, true, savedData::registerNetwork);
            savedData.nodeRemoved(savedNode, oldNetwork, serverLevel);
            savedData.storeReplacementEnergy(worldPosition, replacementShare);
        }

        if (restoredNetworkNode) {
            applyNetworkRedstoneControl(node.getNetwork().getRedstoneControl());
        } else {
            // Preserve the old per-block redstone setting when migrating a legacy world.
            node.getNetwork().setRedstoneControl(super.getRedstoneControl());
        }

        // The legacy value was captured in load(); clear the old per-block buffer so it cannot
        // be reported or serialized alongside the authoritative network energy.
        getEnergyStorage().setEnergyStored(0);
        savedData.registerNetwork(node.getNetwork());
        boolean replacingBank = savedData.hasReplacementEnergy(worldPosition);
        long replacementEnergy = savedData.claimReplacementEnergy(worldPosition);
        boolean hasDropEscrow = savedData.hasDropEnergy(worldPosition);
        long dropEscrow = savedData.claimDropEnergy(worldPosition);
        long legacyItemEnergy = saturatedAdd(legacyEnergy, legacyPendingEnergy);
        if (replacingBank || hasDropEscrow) {
            long escrowEnergy = saturatedAdd(replacementEnergy, dropEscrow);
            if (legacyItemEnergyPayload) escrowEnergy = saturatedAdd(escrowEnergy, legacyItemEnergy);
            node.importLegacyEnergyOnce(escrowEnergy);
            // Retain the migrated amount in the block entity as a fallback copy. The persistent
            // node's LegacyImported flag prevents a second import when SavedData is present.
            legacyEnergy = Math.min(tier.getStorageCapacity(), escrowEnergy);
            legacyPendingEnergy = Math.max(0, escrowEnergy - tier.getStorageCapacity());
            legacyItemEnergyPayload = true;
        } else {
            node.importLegacyEnergyOnce(legacyItemEnergy);
        }

        // The established neighbouring graph absorbs this new node. Network.connect also enforces union-by-size.
        for (Direction direction : Direction.values()) {
            if (level.getBlockEntity(worldPosition.relative(direction)) instanceof CapacitorBankBlockEntity bank
                    && bank.tier == tier && bank.node != null && bank.node.isValid()) {
                bank.node.getNetwork().connect(bank.node, node, absorbed -> savedData.discardNetwork(absorbed, serverLevel));
            }
        }
    }

    @Override
    public void setRedstoneControl(RedstoneControl control) {
        if (node != null && node.isValid()) node.getNetwork().setRedstoneControl(control);
        else super.setRedstoneControl(control);
    }

    @Override
    public RedstoneControl getRedstoneControl() {
        return node != null && node.isValid() ? node.getNetwork().getRedstoneControl() : super.getRedstoneControl();
    }

    @Override
    public boolean isRedstoneBlocked() {
        return node != null && node.isValid() ? node.getNetwork().isRedstoneBlocked() : super.isRedstoneBlocked();
    }

    public boolean isLocallyRedstoneBlocked() { return super.isRedstoneBlocked(); }
    void applyNetworkRedstoneControl(RedstoneControl control) { super.setRedstoneControl(control); }

    public CapacitorBankNetwork getNetwork() { return node == null || !node.isValid() ? null : node.getNetwork(); }
    @Override
    public List<BlockPos> getConfigurables() {
        if (level != null && level.isClientSide) {
            CapacitorBankManager.CapacitorSyncData data = CapacitorBankManager.getData(clientNetworkId);
            return data == null ? List.of(worldPosition) : data.nodes();
        }
        return getPositions();
    }

    private List<BlockPos> getPositions() {
        return node == null || !node.isValid() ? List.of() : node.getNetwork().positions();
    }

    public record SidedEnergy(CapacitorBankNetwork.SidedPos sidedPos, IEnergyStorage storage) {}

    public List<SidedEnergy> getValidPushTargets() {
        if (!(level instanceof ServerLevel) || node == null || !node.isValid()) return List.of();
        List<SidedEnergy> targets = new ArrayList<>();
        for (Direction side : Direction.values()) {
            if (!shouldPushEnergyTo(side)) continue;
            Optional<IEnergyStorage> self = getCapability(net.minecraftforge.common.capabilities.ForgeCapabilities.ENERGY, side).resolve();
            if (self.isEmpty() || !self.get().canExtract()) continue;
            Optional<IEnergyStorage> neighbour = getNeighbouringCapability(net.minecraftforge.common.capabilities.ForgeCapabilities.ENERGY, side).resolve();
            if (neighbour.isPresent() && neighbour.get() != self.get() && neighbour.get().canReceive()) {
                targets.add(new SidedEnergy(new CapacitorBankNetwork.SidedPos(worldPosition, side), neighbour.get()));
            }
        }
        return targets;
    }    public boolean onShiftRightClick(Direction direction, Player player) {
        if (direction.getAxis().getPlane() == Direction.Plane.VERTICAL) {
            return false;
        }

        if (player.getMainHandItem().getItem() instanceof BlockItem || player.getOffhandItem().getItem() instanceof BlockItem) {
            return false;
        }

        if (player.getMainHandItem().is(EIOTags.Items.WRENCH)) {
            return false;
        }

        displayModes.put(direction, DisplayMode.values()[(displayModes.get(direction).ordinal()+1)%DisplayMode.values().length]);
        return true;
    }

    public long getAddedEnergy() {
        if (level != null && level.isClientSide) {
            CapacitorBankManager.CapacitorSyncData data = CapacitorBankManager.getData(clientNetworkId);
            return data == null ? 0 : data.added();
        }
        return node == null || !node.isValid() ? 0 : node.getNetwork().getAddedEnergy() / AVERAGE_IO_OVER_X_TICKS;
    }

    public long getRemovedEnergy() {
        if (level != null && level.isClientSide) {
            CapacitorBankManager.CapacitorSyncData data = CapacitorBankManager.getData(clientNetworkId);
            return data == null ? 0 : data.send();
        }
        return node == null || !node.isValid() ? 0 : node.getNetwork().getSendEnergy() / AVERAGE_IO_OVER_X_TICKS;
    }

    public DisplayMode getDisplayMode(Direction direction) {
        if (getLevel() == null || !Block.shouldRenderFace(getBlockState(), getLevel(), worldPosition, direction, worldPosition.relative(direction))) {
            return DisplayMode.NONE;
        }

        return displayModes.get(direction);
    }
    public void setDisplayMode(Direction direction, DisplayMode mode) {
        displayModes.put(direction, mode);
    }

    @Override
    public AABB getRenderBoundingBox() {
        return AABB.ofSize(new Vec3(worldPosition.getX(), worldPosition.getY(), worldPosition.getZ()), 32, 32, 32);
    }
}
