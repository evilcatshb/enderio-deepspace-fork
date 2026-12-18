package com.enderio.machines.client;

import com.enderio.EnderIO;
import com.enderio.machines.common.blockentity.capacitorbank.CapacitorBankManager;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = EnderIO.MODID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class CapacitorBankClientEvents {
    private CapacitorBankClientEvents() {}
    @SubscribeEvent public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) CapacitorBankManager.clear();
    }
}