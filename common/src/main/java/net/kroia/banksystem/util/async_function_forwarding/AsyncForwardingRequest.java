package net.kroia.banksystem.util.async_function_forwarding;

import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.networking.multi_server.ClientConsoleMessagePacket;
import net.kroia.banksystem.util.BankSystemGenericRequest;
import net.kroia.modutilities.ServerPlayerUtilities;
import net.kroia.modutilities.UtilitiesPlatform;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;

public abstract class AsyncForwardingRequest<
        FuncEnumType extends Enum<FuncEnumType>,
        IN extends AsyncFunctionInputData<FuncEnumType>,
        OUT extends AsyncFunctionOutputData<FuncEnumType>> extends BankSystemGenericRequest<IN, OUT> {

    public static final boolean DEBUG_ENABLE_LOGS = false;

    private final BiFunction<FuncEnumType, byte[], IN> inputConstructor;
    private final BiFunction<FuncEnumType, byte[], OUT> outputConstructor;
    private final Class<FuncEnumType> enumClass;

    public AsyncForwardingRequest(BiFunction<FuncEnumType, byte[], IN> inputConstructor,
                                  BiFunction<FuncEnumType, byte[], OUT> outputConstructor,
                                  Class<FuncEnumType> enumClass)
    {
        this.inputConstructor = inputConstructor;
        this.outputConstructor = outputConstructor;
        this.enumClass = enumClass;
    }

    //@Override
    //public String getRequestTypeID() {
    //    return AsyncServerBankManagerForwardingRequest.class.getName();
    //}
    //@Override
    //public CompletableFuture<AsyncFunctionOutputData <FuncEnumType>> handleOnMasterServer(AsyncFunctionInputData<FuncEnumType> input, UUID playerSender) {
    //    return AsyncBankManager.handlePacketOnMaster(input, playerSender);
    //}

    public static String tryGetPlayerName(UUID player)
    {
        if (player == null)
            return "server";

        if(UtilitiesPlatform.getServer() != null) {
            ServerPlayer serverPlayer = ServerPlayerUtilities.getOnlinePlayer(player);
            if (serverPlayer != null) {
                return serverPlayer.getName().getString();
            }
        }
        String playerName;
        if(BACKEND_INSTANCES.SERVER_BANK_MANAGER != null) {
            ISyncServerBankManager serverBankManager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
            if (serverBankManager != null) {
                User user = serverBankManager.getUserByUUID(player);
                if (user != null) {
                    playerName = user.getName();
                } else
                    playerName = player.toString();
            } else
                playerName = player.toString();
        }
        else
        {
            playerName = player.toString();
        }
        return playerName;
    }

    /**
     * Important function:
     * Add each methode that is allowed to be called from a client directly.
     * Do not allow methods to manipulate data that could be exploited by cheating.
     * An exploit can be done by manually compiling this mod with a custom access methode,
     * that calls for example a bank deposit methode which then deposits items for free.
     * Depositing should only be possible under the control of a server instance and never by a client directly!
     * @param input used to get the function which the requestor wants to access.
     * @return true if the call is safe to use from the client side directly.
     *         false if the call could be as exploit by a client.
     */
    protected abstract boolean isAllowedToCallByClient(IN input);


    /**
     * Important function:
     * Add each methode that is allowed to be called from a slave server that is not marked as "trusted" directly.
     * Do not allow methods to manipulate data that could be exploited by cheating.
     * An exploit can be done by manually compiling this mod with a custom access methode,
     * that calls for example a bank deposit methode which then deposits items for free.
     * Depositing should only be possible under the control of a trusted server instance and never by an untrusted slave!
     * @param input used to get the function which the requestor wants to access.
     * @return true if the call is safe to use from the slave side directly.
     *         false if the call could be as exploit by a slave.
     */
    protected boolean isAllowedToCallByUntrustedSlaveServer(IN input)
    {
        return isAllowedToCallByClient(input);
    }

    protected boolean isRequestAllowed(IN input, String slaveID, @Nullable UUID playerSender, String playerName) {
        if (!slaveID.isEmpty()) {
            if (!isAllowedToCallByUntrustedSlaveServer(input)) {
                if (!BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().isSlaveServerTrusted(slaveID)) {
                    warn("The slave server: '" + slaveID + "' try's to call the function: '" + input.function.toString() + "' which is not allowed for an untrusted slave server!");
                    String userMsg = "§c[BankSystem] Your server '" + slaveID + "' is not trusted by the bank master. " + // SM-312: red
                            "This action is not allowed. Contact a bank admin to grant trust for cross-server bank operations.";
                    if (playerSender != null) {
                        // Player UUID was propagated (e.g. client-initiated request); target them specifically.
                        ClientConsoleMessagePacket.sendRefusalFromMaster(playerSender, userMsg);
                    } else {
                        // Player UUID not propagated (slave-initiated server-side request via ARRS which
                        // drops the UUID). Fall back to broadcasting to all players on the offending slave.
                        // Task #27 follow-up: propagate player UUID through ARRS so we can target precisely.
                        ClientConsoleMessagePacket.sendMessageFromMasterToSlave(slaveID, userMsg);
                    }
                    return false;
                }
            }
        }
        if (playerSender != null) {
            if (!isAllowedToCallByClient(input)) {
                warn("The player '" + playerName + "' try's to call the function: '" + input.function.toString() + "' which is not allowed from the client side!");
                ClientConsoleMessagePacket.sendMessageFromMaster(
                        playerSender,
                        "[BankSystem] This action is not allowed to be initiated directly from a client. " +
                                "If you triggered it through normal in-game UI, this is a bug — please report it."
                );
                return false;
            }
        }
        return true;
    }

    @Override
    public CompletableFuture<OUT> handleOnServer(IN input, ServerPlayer sender) {
        // Backstop (Task #167/#176): ModUtilities routes by role, not link state, so a slave only
        // gets here on a role mismatch (BankSystem slave, ModUtilities not; logged at startup).
        // Never run master handlers on slave state: answer at once with an empty reply (decodes to null).
        if (needsRoutingToMaster())
            return CompletableFuture.completedFuture(outputConstructor.apply(input.function, new byte[0]));
        return handleOnMasterServer(input, "", sender.getUUID());
    }


    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, IN input) {
        buf.writeEnum(input.function);
        buf.writeByteArray(input.encodedParams);
    }

    @Override
    public IN decodeInput(RegistryFriendlyByteBuf buf) {
        FuncEnumType function = buf.readEnum(enumClass);
        byte[] encodedParams = buf.readByteArray();
        return inputConstructor.apply(function, encodedParams);
    }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, OUT output) {
        buf.writeEnum(output.function);
        buf.writeByteArray(output.encodedResult);
    }

    @Override
    public OUT decodeOutput(RegistryFriendlyByteBuf buf) {
        FuncEnumType function = buf.readEnum(enumClass);
        byte[] encodedResult = buf.readByteArray();
        return outputConstructor.apply(function, encodedResult);
    }
}
