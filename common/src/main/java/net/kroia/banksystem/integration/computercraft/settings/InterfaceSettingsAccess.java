package net.kroia.banksystem.integration.computercraft.settings;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.util.MultiServerUtils;
import net.kroia.modutilities.PlayerCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Who may change the settings of a computer block (its owner and BankSystem admins, in reach of the block) and the
 * server side of the settings screen. Shared with the Market Interface: its block calls {@link #open} from
 * {@code useWithoutItem}.
 */
public final class InterfaceSettingsAccess {

    public static final String OWNER_ONLY_KEY = "gui." + BankSystemMod.MOD_ID + ".interface_settings.owner_only";

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;

    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
    }

    private InterfaceSettingsAccess() {}

    /** The block's {@code useWithoutItem}: the client does nothing, the server answers with the screen or the owner-only message. */
    public static InteractionResult open(Level level, Player player, BlockPos pos, InterfaceSettingsHolder holder) {
        if (level.isClientSide())
            return InteractionResult.SUCCESS;
        if (!(player instanceof ServerPlayer sp) || !MultiServerUtils.canInteractWithBankSystem(player.getUUID()))
            return InteractionResult.FAIL;
        mayEdit(sp.getUUID(), holder).thenCompose(allowed -> {
            if (!allowed)
                return CompletableFuture.completedFuture((List<BankAccountData>) null);
            return accountsOf(holder.owner());
        }).thenAccept(accounts -> net.kroia.modutilities.UtilitiesPlatform.getServer().execute(() -> {
            if (accounts == null) {
                PlayerCompat.sendMessage(sp, Component.translatable(OWNER_ONLY_KEY), true);
                return;
            }
            List<OpenInterfaceSettingsPacket.Account> rows = new ArrayList<>();
            for (BankAccountData data : accounts)
                rows.add(new OpenInterfaceSettingsPacket.Account(data.accountNumber, data.accountName));
            OpenInterfaceSettingsPacket.send(sp, pos, rows, holder.settings());
        }));
        return InteractionResult.SUCCESS;
    }

    /** True for the block's owner and for BankSystem admins. Works on master and slaves. */
    public static CompletableFuture<Boolean> mayEdit(UUID player, InterfaceSettingsHolder holder) {
        if (player.equals(holder.owner()))
            return CompletableFuture.completedFuture(true);
        return BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().isBanksystemAdminAsync(player)
                .thenApply(Boolean.TRUE::equals).exceptionally(ex -> false);
    }

    private static CompletableFuture<List<BankAccountData>> accountsOf(UUID owner) {
        if (owner == null)
            return CompletableFuture.completedFuture(List.of());
        return BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().getBankAccountsDataAsync(owner);
    }

    /**
     * Applies {@code incoming} to the block at {@code pos} if {@code player} is in reach and is its owner or an admin;
     * rights and limits the block kind does not offer are dropped. Completes with whether it was saved.
     * Call on the server thread; the answer arrives on it too.
     */
    public static CompletableFuture<Boolean> save(ServerPlayer player, BlockPos pos, InterfaceSettings incoming) {
        if (player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) > BankSystemMod.MAX_INTERACT_DISTANCE_SQR
                || !(player.level().getBlockEntity(pos) instanceof InterfaceSettingsHolder holder))
            return CompletableFuture.completedFuture(false);
        return mayEdit(player.getUUID(), holder).thenCompose(allowed -> {
            CompletableFuture<Boolean> done = new CompletableFuture<>();
            net.kroia.modutilities.UtilitiesPlatform.getServer().execute(() -> {
                if (allowed && player.level().getBlockEntity(pos) == holder) {
                    holder.setSettings(sanitize(holder, incoming));
                    done.complete(true);
                } else
                    done.complete(false);
            });
            return done;
        });
    }

    private static InterfaceSettings sanitize(InterfaceSettingsHolder holder, InterfaceSettings incoming) {
        InterfaceSettings out = new InterfaceSettings();
        for (int account : incoming.exposedAccounts()) {
            List<InterfaceRight> kept = new ArrayList<>();
            for (InterfaceRight right : incoming.rightsOf(account))
                if (right == InterfaceRight.READ || holder.offeredRights().contains(right))
                    kept.add(right);
            out.set(account, kept);
        }
        for (InterfaceLimit limit : holder.offeredLimits())
            out.setLimit(limit.key(), incoming.limit(limit.key(), 0));
        return out;
    }
}
