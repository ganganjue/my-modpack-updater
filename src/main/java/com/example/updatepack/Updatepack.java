package com.example.modpackupdater;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;

/**
 * Main entry point of the mod. The value of {@link #MODID} must match the {@code mod_id}
 * property in {@code gradle.properties} and the {@code modId} declared in
 * {@code META-INF/neoforge.mods.toml}.
 *
 * <p>This mod is client-only: nothing here touches server side code.</p>
 */
@Mod(ModpackUpdater.MODID)
public class ModpackUpdater {
    public static final String MODID = "modpackupdater";

    public static final Logger LOGGER = LogUtils.getLogger();

    public ModpackUpdater(IEventBus modEventBus, ModContainer modContainer) {
        LOGGER.info("[{}] Initializing client-side modpack updater", MODID);
    }
}
