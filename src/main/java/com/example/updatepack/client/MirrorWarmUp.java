package com.example.updatepack.client;

import com.example.updatepack.Updatepack;
import com.example.updatepack.network.MirrorSelector;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

/**
 * Measures the GitHub mirrors while the game is still loading.
 *
 * <p>Doing it here instead of on the first download means the result is ready before the player
 * can even click "update": no mirror probe sits in front of the {@code .mrpack} transfer, and the
 * screen can show the chosen source immediately. The probe itself runs on a daemon thread, so it
 * never holds up the loading screen.</p>
 */
@EventBusSubscriber(modid = Updatepack.MODID, value = Dist.CLIENT)
public final class MirrorWarmUp {
    private MirrorWarmUp() {}

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        // Idempotent, and cheap: only the first call starts the probe.
        MirrorSelector.warmUp(UpdateCheck.OWNER, UpdateCheck.REPO);
    }
}
