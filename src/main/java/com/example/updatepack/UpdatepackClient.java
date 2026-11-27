package com.example.modpackupdater;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;

/**
 * Client-only entry point. This class is never loaded on a dedicated server, so client
 * classes may be referenced here directly.
 *
 * <p>Stage 2 adds the main menu "update" button and its screen here.</p>
 */
@Mod(value = ModpackUpdater.MODID, dist = Dist.CLIENT)
public class ModpackUpdaterClient {
    public ModpackUpdaterClient(ModContainer container) {
        // Client-side wiring (main menu button, update screen) is added in stage 2.
    }
}
