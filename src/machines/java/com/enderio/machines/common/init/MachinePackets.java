package com.enderio.machines.common.init;

import com.enderio.core.common.network.CoreNetwork;
import com.enderio.machines.common.network.PoweredSpawnerSoulPacket;
import com.enderio.machines.common.network.SoulEngineSoulPacket;
import com.enderio.machines.common.network.UpdateCrafterTemplatePacket;
import com.enderio.machines.common.blockentity.capacitorbank.CapacitorBankSyncPacket;
import com.enderio.machines.common.blockentity.capacitorbank.CapacitorBankRemovePacket;
import com.enderio.machines.common.blockentity.capacitorbank.CapacitorBankStatePacket;
import com.enderio.machines.common.blockentity.capacitorbank.CapacitorBankRequestPacket;
import com.enderio.machines.common.souldata.EngineSoul;
import com.enderio.machines.common.souldata.SpawnerSoul;

public class MachinePackets {
    public static void register() {
        //Sync soul data (optional)
        SpawnerSoul.SPAWNER.subscribeAsSyncable(PoweredSpawnerSoulPacket::new);
        EngineSoul.ENGINE.subscribeAsSyncable(SoulEngineSoulPacket::new);

        //packets
        CoreNetwork.registerPacket(new UpdateCrafterTemplatePacket.Handler(), UpdateCrafterTemplatePacket.class);
        CoreNetwork.registerPacket(new PoweredSpawnerSoulPacket.Handler(), PoweredSpawnerSoulPacket.class);
        CoreNetwork.registerPacket(new SoulEngineSoulPacket.Handler(), SoulEngineSoulPacket.class);
        CoreNetwork.registerPacket(new CapacitorBankSyncPacket.Handler(), CapacitorBankSyncPacket.class);
        CoreNetwork.registerPacket(new CapacitorBankRemovePacket.Handler(), CapacitorBankRemovePacket.class);
        CoreNetwork.registerPacket(new CapacitorBankStatePacket.Handler(), CapacitorBankStatePacket.class);
        CoreNetwork.registerPacket(new CapacitorBankRequestPacket.Handler(), CapacitorBankRequestPacket.class);
    }
}
