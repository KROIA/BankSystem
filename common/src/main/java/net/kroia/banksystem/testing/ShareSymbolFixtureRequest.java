package net.kroia.banksystem.testing;

import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.banking.company.ShareSymbolStore;
import net.kroia.banksystem.util.BankSystemGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;

/**
 * BS-328, test only: fixture of {@code ShareLookEditorGuiTests}. {@code true} puts a new PNG into the master's symbol
 * inbox and adds it like {@code /banksystem symbols add}; {@code false} removes it like {@code symbols remove}. The
 * store then syncs by itself. Always the one symbol {@link #SYMBOL}; never for an untrusted slave. Answers "" or the
 * error. Registered by {@link DevBootstrap}.
 */
public class ShareSymbolFixtureRequest extends BankSystemGenericRequest<Boolean, String> {

    public static final ShareSymbolFixtureRequest INSTANCE = new ShareSymbolFixtureRequest();
    public static final String SYMBOL = "zz_bs328_sync";

    @Override
    public String getRequestTypeID() {
        return ShareSymbolFixtureRequest.class.getName();
    }

    @Override
    public CompletableFuture<String> handleOnServer(Boolean add, ServerPlayer sender) {
        return handleOnMasterServer(add, "", sender.getUUID());
    }

    @Override
    public CompletableFuture<String> handleOnMasterServer(Boolean add, String slaveID, @Nullable UUID playerSender) {
        MinecraftServer server = dev.architectury.utils.GameInstance.getServer();
        if (server == null || isFromUntrustedSlave(slaveID)) return CompletableFuture.completedFuture("refused");
        return CompletableFuture.supplyAsync(() -> {
            ShareSymbolStore store = BankSystemModBackend.getInstances_forTesting().SHARE_SYMBOL_STORE;
            if (store == null) return "no symbol store";
            String err;
            if (add) {
                try {
                    writeInboxPng(server);
                } catch (IOException e) {
                    return e.toString();
                }
                err = store.adminAdd(SYMBOL);
            } else {
                err = store.isValidSymbolId(SYMBOL) ? store.adminRemove(SYMBOL) : null;
            }
            return err == null ? "" : err;
        }, server);
    }

    /** Random pixels: the client can't have the texture in its disk cache, so it has to download it. */
    private static void writeInboxPng(MinecraftServer server) throws IOException {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < 16; x++)
            for (int y = 0; y < 16; y++) img.setRGB(x, y, 0xFF000000 | ThreadLocalRandom.current().nextInt(0x1000000));
        Path inbox = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("BankSystem").resolve("share_symbols").resolve("inbox");
        Files.createDirectories(inbox);
        ImageIO.write(img, "png", inbox.resolve(SYMBOL + ".png").toFile());
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, Boolean input) { ByteBufCodecs.BOOL.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, String output) { ByteBufCodecs.STRING_UTF8.encode(buf, output); }

    @Override
    public Boolean decodeInput(RegistryFriendlyByteBuf buf) { return ByteBufCodecs.BOOL.decode(buf); }

    @Override
    public String decodeOutput(RegistryFriendlyByteBuf buf) { return ByteBufCodecs.STRING_UTF8.decode(buf); }
}
