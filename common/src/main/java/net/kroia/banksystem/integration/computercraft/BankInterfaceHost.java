package net.kroia.banksystem.integration.computercraft;

import net.minecraft.world.Container;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** The block entity behind a {@link BankInterfaceLogic}: stored owner and the two item buffers. */
public interface BankInterfaceHost {
    BlockEntity blockEntity();

    /** The player who placed the block, or null when it was placed without one. */
    @Nullable UUID owner();

    /** Items waiting to be deposited; hoppers and pipes insert here. */
    Container input();

    /** Withdrawn items; hoppers and pipes extract here. */
    Container output();
}
