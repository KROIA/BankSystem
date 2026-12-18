package net.kroia.banksystem.fabric;

import dev.architectury.platform.Platform;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.util.BankSystemGuiScreen;

public final class BankSystemFabric implements ModInitializer {
    @Override
    public void onInitialize() {

        // Client Events
        if(FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT) {
            ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
                BankSystemModBackend.onClientSetup();
            });
        }


        // Server Events
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            BankSystemModBackend.onServerSetup();
        });

        // Handle world load (start)
        ServerLifecycleEvents.SERVER_STARTED.register((server)->
        {
            BankSystemModBackend.onServerStart(server);
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(BankSystemModBackend::onServerStop);


        // Player Events
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            BankSystemModBackend.onPlayerJoin(handler.getPlayer());
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            BankSystemModBackend.onPlayerLeave(handler.getPlayer());
        });



        /*ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            // code to run when leaving a server
            BankSystemModBackend.onPlayerLeaveClientSide();
        });*/


        // Run our common setup.
        BankSystemMod.init();

        // BS-353: tint source type for items/stamped_card.json (before the first resource reload)
        //if (FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT) net.kroia.banksystem.client.render.CardTintSource.registerViaVanillaMapper(); // mc>=1.21.4

        // Register Fabric Transfer API item storage providers (must run after BE types exist).
        FabricItemStorageProviders.register();

        // CC: Tweaked is optional: the peripheral classes are only touched when it is installed.
        if (net.kroia.banksystem.integration.computercraft.ComputerCraftSupport.isInstalled())
            FabricComputerCraft.register();

        if (isJeiLoaded() && Platform.getEnv() == EnvType.CLIENT) {
            BankSystemGuiScreen.setJeiModLoaded(true);
        }
    }


    public static boolean isJeiLoaded() {
        return FabricLoader.getInstance().isModLoaded("jei");
    }
}
