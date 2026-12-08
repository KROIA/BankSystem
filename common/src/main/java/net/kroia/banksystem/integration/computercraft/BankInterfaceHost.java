package net.kroia.banksystem.integration.computercraft;

import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** The block entity behind a {@link BankInterfaceLogic}: stored owner, the settings and the two item buffers. */
public interface BankInterfaceHost {
    BlockEntity blockEntity();

    /** The player who placed the block, or null when it was placed without one. */
    @Nullable UUID owner();

    /** Which accounts the scripts see and what they may do on them; checked on every call. */
    InterfaceSettings settings();

    /** Items waiting to be deposited; hoppers and pipes insert here. */
    Container input();

    /** Withdrawn items; hoppers and pipes extract here. */
    Container output();
}
