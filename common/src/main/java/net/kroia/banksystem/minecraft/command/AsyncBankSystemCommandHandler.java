package net.kroia.banksystem.minecraft.command;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bankaccount.IAsyncBankAccount;
import net.kroia.banksystem.api.bankmanager.IAsyncBankManager;
import net.kroia.banksystem.api.command.IAsyncBankSystemCommandHandler;
import net.kroia.banksystem.api.command.IServerBankSystemCommandHandler;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bankaccount.AsyncBankAccount;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.networking.ui.SyncOpenGUIPacket;
import net.kroia.banksystem.networking.multi_server.ServerInfoRequest;
import net.kroia.banksystem.networking.multi_server.ServerNetworkInfoRequest;
import net.kroia.banksystem.networking.multi_server.TransferStatusRequest;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MultiServerUtils;
import net.kroia.banksystem.util.async_function_forwarding.AsyncForwardingRequest;
import net.kroia.banksystem.util.async_function_forwarding.AsyncFunctionDataCodecs;
import net.kroia.banksystem.util.async_function_forwarding.AsyncFunctionInputData;
import net.kroia.banksystem.util.async_function_forwarding.AsyncFunctionOutputData;
import net.kroia.modutilities.ServerPlayerUtilities;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.minecraft.ChatFormatting;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class AsyncBankSystemCommandHandler implements IAsyncBankSystemCommandHandler {
    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
        ServerBankAccount.setBackend(backend);
    }



    /**
     * Enumeration to specify each function that can be forwarded
     */
    public enum FunctionType
    {
        //Banksystem_manage,
        //Banksystem_setBankSystemAdminMode,
        //Banksystem_setBankSystemAdminMode_user,
        Banksystem_allowItem,
        Banksystem_disallowItem,

        Money,
        Money_add,
        Money_add_user,
        Money_set,
        Money_set_user,
        Money_remove,
        Money_remove_user,
        Money_send_user,
        Money_circulation,



        Bank_create,
        Bank_show_user,
        Banksystem_freeze,
        Banksystem_alerts,
        Banksystem_auditreport

    }

    /**
     * Map of codec pairs for each function
     * If a codec is set to null, that means the argument is not available.
     *      -> inputParamsCodec  == null: The function does not take any parameters
     *      -> outputParamsCodec == null: The function does not return any value
     */
    private static AsyncFunctionDataCodecs codecPacket(@Nullable StreamCodec<RegistryFriendlyByteBuf, ?> inputParamsCodec)
    {
        return new AsyncFunctionDataCodecs(BankIdentifyAndDataPacket.streamCodec(inputParamsCodec), ByteBufCodecs.BOOL.cast());
    }
    private static AsyncFunctionDataCodecs codecPacket(@Nullable StreamCodec<RegistryFriendlyByteBuf, ?> inputParamsCodec, @Nullable StreamCodec<RegistryFriendlyByteBuf, ?> outputParamsCodec)
    {
        return new AsyncFunctionDataCodecs(BankIdentifyAndDataPacket.streamCodec(inputParamsCodec), outputParamsCodec);
    }
    public static final Map<FunctionType, AsyncFunctionDataCodecs> codecs = new HashMap<>(){{
        //put(FunctionType.GetAccountDataAsync_1,             codecPacket(null, BankAccountData.STREAM_CODEC));
        //put(FunctionType.Banksystem_manage,                 codecPacket(null));
        //put(FunctionType.Banksystem_setBankSystemAdminMode,         codecPacket(ByteBufCodecs.BOOL.cast()));
        //put(FunctionType.Banksystem_setBankSystemAdminMode_user,    codecPacket(ParamGroup_String_Bool.STREAM_CODEC));
        put(FunctionType.Banksystem_allowItem,                      codecPacket(ItemID.STREAM_CODEC));
        put(FunctionType.Banksystem_disallowItem,                   codecPacket(ItemID.STREAM_CODEC));

        put(FunctionType.Money,                                     codecPacket(null));
        put(FunctionType.Money_add,                                 codecPacket(ByteBufCodecs.DOUBLE.cast()));
        put(FunctionType.Money_add_user,                            codecPacket(ParamGroup_String_Double.STREAM_CODEC));
        put(FunctionType.Money_set,                                 codecPacket(ByteBufCodecs.DOUBLE.cast()));
        put(FunctionType.Money_set_user,                            codecPacket(ParamGroup_String_Double.STREAM_CODEC));
        put(FunctionType.Money_remove,                              codecPacket(ByteBufCodecs.DOUBLE.cast()));
        put(FunctionType.Money_remove_user,                         codecPacket(ParamGroup_String_Double.STREAM_CODEC));
        put(FunctionType.Money_send_user,                           codecPacket(ParamGroup_String_Double.STREAM_CODEC));
        put(FunctionType.Money_circulation,                         codecPacket(null));

        put(FunctionType.Bank_create,                               codecPacket(ByteBufCodecs.STRING_UTF8.cast(), ByteBufCodecs.INT.cast()));
        put(FunctionType.Bank_show_user,                            codecPacket(ByteBufCodecs.STRING_UTF8.cast()));
        put(FunctionType.Banksystem_freeze,                         codecPacket(ParamGroup_int_int.STREAM_CODEC));
        put(FunctionType.Banksystem_alerts,                         codecPacket(ByteBufCodecs.BOOL.cast()));
        put(FunctionType.Banksystem_auditreport,                    codecPacket(ByteBufCodecs.INT.cast(), ByteBufCodecs.STRING_UTF8.cast()));

    }};

    /**
     * Specialized InputData class, acting as data container for function input arguments
     */
    public static class InputData extends AsyncFunctionInputData<FunctionType> {
        public InputData(FunctionType function, byte[] encodedParams) {
            super(function, codecs.get(function).inputParamsCodec, encodedParams);
        }
        public InputData(FunctionType function) {
            super(function, codecs.get(function).inputParamsCodec);
        }
        public static <T> InputData of(FunctionType functionType, UUID commandExecutorPlayer, T result)
        {
            BankIdentifyAndDataPacket<T> packet = BankIdentifyAndDataPacket.of(commandExecutorPlayer, result);
            return (InputData) AsyncFunctionInputData.of(codecs.get(functionType).inputParamsCodec, functionType, packet, InputData::new);
        }
        public static InputData of(FunctionType functionType, UUID commandExecutorPlayer)
        {
            BankIdentifyAndDataPacket packet = BankIdentifyAndDataPacket.of(commandExecutorPlayer, null);
            return (InputData) AsyncFunctionInputData.of(codecs.get(functionType).inputParamsCodec, functionType, packet, InputData::new);
        }
    }

    /**
     * Specialized OutputData class, acting as data container for function return values
     */
    public static class OutputData extends AsyncFunctionOutputData<FunctionType> {

        public OutputData(FunctionType function, byte[] encodedResult) {
            super(function, codecs.get(function).outputParamsCodec, encodedResult);
        }
        public OutputData(FunctionType function) {
            super(function, codecs.get(function).outputParamsCodec);
        }
        public static <T> OutputData of(FunctionType functionType, T result)
        {
            return (OutputData) AsyncFunctionOutputData.of(codecs.get(functionType).outputParamsCodec, functionType, result, OutputData::new);
        }
        public static OutputData of(FunctionType functionType)
        {
            return (OutputData) AsyncFunctionOutputData.of(functionType, OutputData::new);
        }
    }

    /**
     * Specialized Request class to transport the data packets to the master
     */
    public static class Request extends AsyncForwardingRequest<FunctionType, InputData, OutputData>
    {
        public static final Request instance = (Request) AsynchronousRequestResponseSystem.register(new Request());
        public Request() {
            super(InputData::new, OutputData::new, FunctionType.class);
        }
        @Override
        public String getRequestTypeID() {
            return Request.class.getName();
        }

        /** Issue #85: the audit report runs on the DB worker; the slave never refunds, and a false failure invites a repeated money command. */
        @Override
        public long getTimeoutMs() { return SLOW_READ_TIMEOUT_MS; }

        @Override
        public CompletableFuture<OutputData> sendRequestToServer(InputData input)
        {
            if(BankSystemMod.ENABLE_DEV_FEATURES && AsyncForwardingRequest.DEBUG_ENABLE_LOGS)
                info("Sending request to server for command: "+input.function.toString());
            return super.sendRequestToServer(input);
        }

        /**
         * Gets called by the Request handler on the master side
         * @param input the input data provided by the function call
         * @param playerSender the player. If null, no player has sent the request (server only request)
         * @return the response data future for to send back to the requestor
         */
        @Override
        public CompletableFuture<OutputData> handleOnMasterServer(InputData input, String slaveID, @Nullable UUID playerSender) {
            BankIdentifyAndDataPacket inputData = input.decodeParams();
            UUID executorPlayer = inputData.commandExecutorPlayer;
            if(executorPlayer == null)
            {
                error("Commands can only be called by a player! Command: "+input.function.toString());
                return CompletableFuture.completedFuture(OutputData.of(input.function, false));
            }
            String playerName = tryGetPlayerName(executorPlayer);
            String playerInfo = " from player: " + playerName;
            if(playerSender != null) {
                playerName = tryGetPlayerName(playerSender);
                warn("The player '"+playerName+"' try's to call the command: '"+input.function.toString()+"' directly from the client side, which is not allowed!");
                return CompletableFuture.completedFuture(OutputData.of(input.function, false));
            }
            // The executor UUID is asserted by the slave, so an untrusted slave could run any command as any player.
            if(!isRequestAllowed(input, slaveID, null, playerName))
                return CompletableFuture.completedFuture(OutputData.of(input.function));

            if(BankSystemMod.ENABLE_DEV_FEATURES && AsyncForwardingRequest.DEBUG_ENABLE_LOGS)
                info("Received request to handle on master server for command: "+input.function.toString() + playerInfo);


            IServerBankSystemCommandHandler commandHandler = BACKEND_INSTANCES.COMMAND_HANDLER.getSync();
            if(commandHandler == null) {
                if(BACKEND_INSTANCES.isSlaveServer)
                {
                    throw new RuntimeException("[AsyncBankSystemCommandHandler]: This server is configured to be a slave server but the slave seems not to be connected to its master.\n" +
                            "This server instance has no IServerBankManager!");
                }
                throw new RuntimeException("Server bank manager not found");
            }

            boolean result=false;
            switch (input.function) {
               // case FunctionType.Banksystem_setBankSystemAdminMode ->			result = commandHandler.banksystem_setBankSystemAdminMode(executorPlayer, (boolean)inputData.extra);
               /* case FunctionType.Banksystem_setBankSystemAdminMode_user ->		{
                    ParamGroup_String_Bool data = (ParamGroup_String_Bool)inputData.extra;
                    result = commandHandler.banksystem_setBankSystemAdminMode_user(executorPlayer, data.string, data.boolValue);
                }*/
                case FunctionType.Banksystem_allowItem ->                   result = commandHandler.banksystem_allowItem(executorPlayer, (ItemID)inputData.extra);
                case FunctionType.Banksystem_disallowItem ->                result = commandHandler.banksystem_disallowItem(executorPlayer, (ItemID)inputData.extra);
                case FunctionType.Money_add ->                              result = commandHandler.money_add(executorPlayer, (double)inputData.extra);
                case FunctionType.Money_add_user ->  {
                    ParamGroup_String_Double data = (ParamGroup_String_Double)inputData.extra;
                    result = commandHandler.money_add_user(executorPlayer, data.string, data.doubleValue);
                }
                case FunctionType.Money ->				                    result = commandHandler.money(executorPlayer);
                case FunctionType.Money_set ->				                result = commandHandler.money_set(executorPlayer, (double)inputData.extra);
                case FunctionType.Money_set_user ->				            {
                    ParamGroup_String_Double data = (ParamGroup_String_Double)inputData.extra;
                    result =  commandHandler.money_set_user(executorPlayer, data.string, data.doubleValue);
                }
                case FunctionType.Money_remove ->				            result = commandHandler.money_remove(executorPlayer, (double)inputData.extra);
                case FunctionType.Money_remove_user ->				        {
                    ParamGroup_String_Double data = (ParamGroup_String_Double)inputData.extra;
                    result = commandHandler.money_remove_user(executorPlayer, data.string, data.doubleValue);
                }
                case FunctionType.Money_send_user ->				        {
                    ParamGroup_String_Double data = (ParamGroup_String_Double)inputData.extra;
                    result = commandHandler.money_send_user(executorPlayer, data.string, data.doubleValue);
                }
                case FunctionType.Money_circulation ->				        result = commandHandler.money_circulation(executorPlayer);
                case FunctionType.Bank_create -> {
                    int accountNr = commandHandler.bank_create(executorPlayer, (String)inputData.extra);
                    return CompletableFuture.completedFuture(OutputData.of(input.function, accountNr));
                }
                case FunctionType.Bank_show_user ->                         result = commandHandler.bank_show_user(executorPlayer, (String)inputData.extra);
                case FunctionType.Banksystem_freeze -> {
                    ParamGroup_int_int data = (ParamGroup_int_int)inputData.extra;
                    result = commandHandler.banksystem_freeze(executorPlayer, data.a, data.b);
                }
                case FunctionType.Banksystem_alerts ->                      result = commandHandler.banksystem_alerts(executorPlayer, (Boolean)inputData.extra);
                case FunctionType.Banksystem_auditreport -> {
                    // Task #113: the digest is written off the main thread; the reply waits for it.
                    return commandHandler.banksystem_auditreport(executorPlayer, (Integer)inputData.extra)
                            .thenApply(path -> OutputData.of(input.function, path));
                }
            }

            return CompletableFuture.completedFuture(OutputData.of(input.function, result));
        }
        @Override
        protected boolean isAllowedToCallByClient(InputData input)
        {
            return false;
        }

        /** Read-only commands. The answer goes to the slave the executor joined last (see ClientConsoleMessagePacket#targetSlaves), not into this response. */
        @Override
        protected boolean isAllowedToCallByUntrustedSlaveServer(InputData input)
        {
            return input.function == FunctionType.Money || input.function == FunctionType.Money_circulation;
        }
    }

    /**
     * Makes sure that the instance exists from the beginning on and not only on the first usage
     */
    public static void setupNetworkPacket()
    {
        Request instance = Request.instance;
    }

    //private static Request forwardingRequest()
    //{
    //    return Request.instance;
    //}
    /**
     * Issue #79: a failed request (timeout, disconnect) or a null reply (master answered, outcome unknown) fails the
     * future instead of leaving it pending forever. Each command tells the admin through {@link #reportFailure}.
     */
    private CompletableFuture<OutputData> sendRequest(InputData input)
    {
        CompletableFuture<OutputData> tmpFuture;
        tmpFuture = Request.instance.sendRequestToMaster(input);

        CompletableFuture<OutputData> future = tmpFuture.thenApply(outputData ->{
            if(outputData == null)
                throw new IllegalStateException("null ARRS reply: " + input.function);
            if(BankSystemMod.ENABLE_DEV_FEATURES && AsyncForwardingRequest.DEBUG_ENABLE_LOGS)
                info("Response received for request: "+ input.function.toString());
            return outputData;
        });
        future.whenComplete((o, ex) -> {
            if(ex != null)
                warn("Request " + input.function + " failed: " + TransferStatusRequest.cause(ex));
        });
        return future;
    }



    // ================================================================================================================
    //
    //
    //       Custom Objects to hold multiple parameters, passed by a function call
    //       These objects are used to bundle the arguments from a function that uses multiple arguments
    //
    //
    // ================================================================================================================

    public record BankIdentifyAndDataPacket<T>(UUID commandExecutorPlayer, T extra) {

        public static <T> BankIdentifyAndDataPacket<T> of(UUID commandExecutorPlayer, T extra)
        {
            return new BankIdentifyAndDataPacket<>(commandExecutorPlayer, extra);
        }

        // Encode: write accountNr, itemID, then the extra using the provided codec
        public static <T> void encode(
                RegistryFriendlyByteBuf buf,
                BankIdentifyAndDataPacket<T> params,
                StreamCodec<RegistryFriendlyByteBuf, T> extraCodec
        ) {
            buf.writeUUID(params.commandExecutorPlayer);
            ExtraCodecUtils.nullable(extraCodec).encode(buf, params.extra);
        }

        // Decode: read accountNr, itemID, then the extra using the provided codec
        public static <T> BankIdentifyAndDataPacket<T> decode(
                RegistryFriendlyByteBuf buf,
                StreamCodec<RegistryFriendlyByteBuf, T> extraCodec
        ) {
            UUID commandExecutorPlayer = buf.readUUID();
            T extra = ExtraCodecUtils.nullable(extraCodec).decode(buf);
            return new BankIdentifyAndDataPacket<>(commandExecutorPlayer, extra);
        }

        // Factory to build a StreamCodec for a specific extra type
        public static <T> StreamCodec<RegistryFriendlyByteBuf, BankIdentifyAndDataPacket<T>> streamCodec(
                StreamCodec<RegistryFriendlyByteBuf, T> extraCodec
        ) {
            return StreamCodec.of(
                    (buf, params) -> encode(buf, params, extraCodec),
                    buf -> decode(buf, extraCodec)
            );
        }
    }

    private record ParamGroup_int_int(int a, int b)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_int_int> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.INT, p -> p.a,
                ByteBufCodecs.INT, p -> p.b,
                ParamGroup_int_int::new
        );
    }
    private record ParamGroup_UUID_int(UUID uuid, int integer)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_UUID_int> STREAM_CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, p -> p.uuid,
                ByteBufCodecs.INT, p -> p.integer,
                ParamGroup_UUID_int::new
        );
    }
    private record ParamGroup_User_int(User user, int integer)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_User_int> STREAM_CODEC = StreamCodec.composite(
                User.STREAM_CODEC, p -> p.user,
                ByteBufCodecs.INT, p -> p.integer,
                ParamGroup_User_int::new
        );
    }
    private record ParamGroup_ItemID_long(ItemID itemID, long longValue)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_ItemID_long> STREAM_CODEC = StreamCodec.composite(
                ItemID.STREAM_CODEC, p -> p.itemID,
                ByteBufCodecs.VAR_LONG, p -> p.longValue,
                ParamGroup_ItemID_long::new
        );
    }
    private record ParamGroup_String_Double(String string, double doubleValue)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_String_Double> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, p -> p.string,
                ByteBufCodecs.DOUBLE, p -> p.doubleValue,
                ParamGroup_String_Double::new
        );
    }
    private record ParamGroup_String_Bool(String string, boolean boolValue)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_String_Bool> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, p -> p.string,
                ByteBufCodecs.BOOL, p -> p.boolValue,
                ParamGroup_String_Bool::new
        );
    }

    // ================================================================================================================
    //
    //
    //       Main Interface implementation below
    //
    //
    // ================================================================================================================

    @Override
    public CompletableFuture<Boolean> banksystem_manage_async(@NotNull UUID executor) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        CompletableFuture<Boolean> isAdmin = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().isBanksystemAdminAsync(executor).thenApply(java.util.Objects::requireNonNull);
        failInto(isAdmin, future, executor);
        isAdmin.thenAcceptAsync(result -> {
            ServerPlayer player = ServerPlayerUtilities.getOnlinePlayer(executor);
            if(result)
            {
                // Open screen for settings GUI
                SyncOpenGUIPacket.send_openBankSystemManageScreen(player);
                future.complete(true);
            }
            else
            {
                if (player != null) // SM-312: one red line, like every command refusal
                    player.sendSystemMessage(Component.literal(ServerBankSystemCommandHandler.NO_ADMIN_MESSAGE).withStyle(ChatFormatting.RED));
                future.complete(false);
            }
        });
        return future;
    }

   /* @Override
    public CompletableFuture<Boolean> banksystem_setBankSystemAdminMode_async(@NotNull UUID executor, boolean isAdmin) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Banksystem_setBankSystemAdminMode, executor, isAdmin));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> banksystem_setBankSystemAdminMode_user_async(@NotNull UUID executor, String userName, boolean isAdmin) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Banksystem_setBankSystemAdminMode_user, executor, new ParamGroup_String_Bool(userName, isAdmin)));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }*/

    @Override
    public CompletableFuture<Boolean> banksystem_allowItem_async(@NotNull UUID executor, ItemID itemID) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Banksystem_allowItem, executor, itemID));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> banksystem_freeze_async(@NotNull UUID executor, int accountNumber, int mode) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Banksystem_freeze, executor, new ParamGroup_int_int(accountNumber, mode)));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> banksystem_alerts_async(@NotNull UUID executor, boolean enabled) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Banksystem_alerts, executor, enabled));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<String> banksystem_auditreport_async(@NotNull UUID executor, int hours) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture("");
        CompletableFuture<String> future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(sendRequest(InputData.of(FunctionType.Banksystem_auditreport, executor, hours)), future);
        future.whenComplete((path, ex) -> {
            if(ex != null)
                reportFailure(executor, ex);
        });
        return future.thenApply(path -> path == null ? "" : path);
    }

    @Override
    public CompletableFuture<Boolean> banksystem_disallowItem_async(@NotNull UUID executor, ItemID itemID) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Banksystem_disallowItem, executor, itemID));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }
    @Override
    public CompletableFuture<Boolean> banksystem_serverInfo_async(@NotNull UUID executor)
    {
        MinecraftServer server = UtilitiesPlatform.getServer();
        if(server == null)
            return CompletableFuture.completedFuture(false);

        ServerPlayerUtilities.printToClientConsole(executor, ServerInfoRequest.createInfo(server).toString());
        return CompletableFuture.completedFuture(true);
    }
    @Override
    public CompletableFuture<Boolean> banksystem_serverNetworkInfo_async(@NotNull UUID executor)
    {
        MinecraftServer server = UtilitiesPlatform.getServer();
        if(server == null)
            return CompletableFuture.completedFuture(false);
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        // BS-292: admin check first; the master serves the request below as console (no player sent)
        CompletableFuture<Boolean> isAdmin = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().isBanksystemAdminAsync(executor).thenApply(java.util.Objects::requireNonNull);
        failInto(isAdmin, future, executor);
        isAdmin.thenAccept(result -> {
            if(!result)
            {
                ServerPlayer player = ServerPlayerUtilities.getOnlinePlayer(executor);
                if (player != null)
                    player.sendSystemMessage(Component.literal(ServerBankSystemCommandHandler.NO_ADMIN_MESSAGE).withStyle(ChatFormatting.RED));
                future.complete(false);
                return;
            }
            var infoFuture = ServerNetworkInfoRequest.sendRequest().thenApply(o -> {
                if(o == null)
                    throw new IllegalStateException("null ARRS reply: server network info");
                return o;
            });
            failInto(infoFuture, future, executor);
            infoFuture.thenAccept(serverNetworkInfo -> {
                StringBuilder builder = new StringBuilder();
                builder.append("§8============================================\n");
                List<ServerInfoRequest.ServerInfo> servers = serverNetworkInfo.servers();
                for(int i = 0; i < servers.size(); i++)
                {
                    builder.append(servers.get(i));
                    if(i < servers.size()-1)
                        builder.append("\n");
                }
                builder.append("\n§8============================================");
                ServerPlayerUtilities.printToClientConsole(executor, builder.toString());
                future.complete(true);
            });
        });
        return future;
    }


    @Override
    public CompletableFuture<Boolean> money_async(@NotNull UUID executor)
    {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Money, executor));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> money_add_async(UUID executor, double amount) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Money_add, executor, amount));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> money_add_user_async(UUID executor, String userName, double amount) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Money_add_user, executor, new ParamGroup_String_Double(userName, amount)));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> money_set_async(@NotNull UUID executor, double amount) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Money_set, executor, amount));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> money_set_user_async(@NotNull UUID executor, String userName, double amount) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Money_set_user, executor, new ParamGroup_String_Double(userName, amount)));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> money_remove_async(@NotNull UUID executor, double amount) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Money_remove, executor, amount));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> money_remove_user_async(@NotNull UUID executor, String userName, double amount) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Money_remove_user, executor, new ParamGroup_String_Double(userName, amount)));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> money_send_user_async(@NotNull UUID executor, String toUserName, double amount) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Money_send_user, executor, new ParamGroup_String_Double(toUserName, amount)));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> money_circulation_async(@NotNull UUID executor) {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Money_circulation, executor));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }




    @Override
    public CompletableFuture<Boolean> bank_manage_async(@NotNull UUID executor)
    {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<IAsyncBankAccount> account = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().getOrCreatePersonalBankAccountAsync(executor);
        CompletableFuture<Boolean> isAdmin = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync().isBanksystemAdminAsync(executor).thenApply(java.util.Objects::requireNonNull);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        failInto(account, future, executor);
        failInto(isAdmin, future, executor);

        account.thenAccept(result -> {
            if(result == null)
            {
                //ServerPlayerUtilities.printToClientConsole(player, BankSystemTextMessages.getUserNotFoundMessage(player.getName().getString()));
                future.complete(false);
                return;
            }
            isAdmin.thenAccept(bool -> {
                ServerPlayer player = ServerPlayerUtilities.getOnlinePlayer(executor);
                if (player == null) { future.complete(false); return; }
                SyncOpenGUIPacket.send_openBankAccountScreen(player, player.getUUID(), result.getAccountNumberAsync(), bool);
                future.complete(true);
            });
        });
        return future;
    }
    @Override
    public CompletableFuture<Boolean> bank_manage_account_async(@NotNull UUID executor, String accountName)
    {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        IAsyncBankManager manager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync();
        CompletableFuture<IAsyncBankAccount> account = manager.getBankAccountByNameAsync(accountName);
        CompletableFuture<Boolean> isAdmin = manager.isBanksystemAdminAsync(executor).thenApply(java.util.Objects::requireNonNull);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        failInto(account, future, executor);
        failInto(isAdmin, future, executor);

        account.thenAccept(result -> {

            if(result == null)
            {
                future.complete(false);
                return;
            }
            // Issue #79: a null Boolean reply fails (unknown outcome -> reportFailure) instead of an unboxing NPE that hangs.
            CompletableFuture<Boolean> hasPermission = result.hasUserAsync(executor).thenApply(java.util.Objects::requireNonNull);
            failInto(hasPermission, future, executor);
            hasPermission.thenAccept(hasPermissionResult -> {
                isAdmin.thenAccept(isAdminResult -> {

                    if(!hasPermissionResult && !isAdminResult) {
                        future.complete(false);
                        return;
                    }
                    ServerPlayer player = ServerPlayerUtilities.getOnlinePlayer(executor);
                    if (player == null) { future.complete(false); return; }
                    SyncOpenGUIPacket.send_openBankAccountScreen(player, player.getUUID(), result.getAccountNumberAsync(), isAdminResult);
                    future.complete(true);
                });
            });
        });
        return future;
    }


    @Override
    public CompletableFuture<Boolean> bank_manage_account_async(@NotNull UUID executor, int accountNr)
    {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        IAsyncBankManager manager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getAsync();
        CompletableFuture<IAsyncBankAccount> account = manager.getBankAccountAsync(accountNr);
        CompletableFuture<Boolean> isAdmin = manager.isBanksystemAdminAsync(executor).thenApply(java.util.Objects::requireNonNull);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        failInto(account, future, executor);
        failInto(isAdmin, future, executor);

        account.thenAccept(result -> {

            if(result == null)
            {
                future.complete(false);
                return;
            }
            // Issue #79: a null Boolean reply fails (unknown outcome -> reportFailure) instead of an unboxing NPE that hangs.
            CompletableFuture<Boolean> hasPermission = result.hasUserAsync(executor).thenApply(java.util.Objects::requireNonNull);
            failInto(hasPermission, future, executor);
            hasPermission.thenAccept(hasPermissionResult -> {
                isAdmin.thenAccept(isAdminResult -> {

                    if(!hasPermissionResult && !isAdminResult) {
                        future.complete(false);
                        return;
                    }
                    ServerPlayer player = ServerPlayerUtilities.getOnlinePlayer(executor);
                    if (player == null) { future.complete(false); return; }
                    SyncOpenGUIPacket.send_openBankAccountScreen(player, player.getUUID(), result.getAccountNumberAsync(), isAdminResult);
                    future.complete(true);
                });
            });
        });
        return future;
    }

    @Override
    public CompletableFuture<IAsyncBankAccount> bank_create_async(@NotNull UUID executor, String accountName)
    {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(null);
        CompletableFuture<Integer> accountNrFuture = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(sendRequest(InputData.of(FunctionType.Bank_create, executor, accountName)), accountNrFuture);
        accountNrFuture.whenComplete((accountNr, throwable) -> {
            if(throwable != null)
            {
                reportFailure(executor, throwable);
                return;
            }
            boolean success = accountNr != null && accountNr > 0;
            // SM-312: log only. The master already told the player why it refused or failed; no second chat line.
            info("Async command execution result for command "+FunctionType.Bank_create.name()+" from player: "+Request.tryGetPlayerName(executor)+" Result: "+(success?"Success":"Failure"));
        });
        return accountNrFuture.thenApply(accountNr -> AsyncBankAccount.createSlaveServerBank(accountNr));
    }


    @Override
    public CompletableFuture<Boolean> bank_show_user_async(@NotNull UUID executor, String userName)
    {
        if(!MultiServerUtils.checkConnectionToMaster(executor))
            return CompletableFuture.completedFuture(false);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(InputData.of(FunctionType.Bank_show_user, executor, userName));
        handleResponse(outputDataFuture, executor);
        CompletableFuture<Boolean>  future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }





    private static void handleResponse(CompletableFuture<OutputData> response, UUID executor)
    {
        response.whenComplete((result, throwable) -> {
            if(throwable != null)
            {
                reportFailure(executor, throwable);
                return;
            }
            String playerName = Request.tryGetPlayerName(executor);
            boolean success = Boolean.TRUE.equals(result.decodeResult());
            // SM-312: log only. The master already told the player why it refused or failed; no second chat line.
            info("Async command execution result for command "+result.function.name()+" from player: "+playerName+" Result: "+(success?"Success":"Failure"));
        });
    }

    /**
     * Issue #79: a forwarded command failed (timeout, not sent, null reply, disconnect). The outcome may be unknown, so the admin
     * is told to check instead of being told it failed.
     */
    static void reportFailure(UUID executor, Throwable ex)
    {
        error("Async command execution failed for player: " + Request.tryGetPlayerName(executor), TransferStatusRequest.cause(ex));
        ServerPlayerUtilities.printToClientConsole(executor, net.kroia.banksystem.util.BankSystemTextMessages.getMasterRequestFailedMessage());
    }

    /** Issue #79: when {@code src} fails, {@code dst} fails with it and the admin is told once. */
    private static void failInto(CompletableFuture<?> src, CompletableFuture<?> dst, UUID executor)
    {
        src.whenComplete((r, ex) -> {
            if(ex != null && dst.completeExceptionally(ex))
                reportFailure(executor, ex);
        });
    }

    private static void info(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[AsyncBankSystemCommandHandler] " + msg);
    }
    private static void error(String msg)
    {
        BACKEND_INSTANCES.LOGGER.error("[AsyncBankSystemCommandHandler] " + msg);
    }
    private static void error(String msg, Throwable e)
    {
        BACKEND_INSTANCES.LOGGER.error("[AsyncBankSystemCommandHandler] " + msg, e);
    }
    private static void warn(String msg)
    {
        BACKEND_INSTANCES.LOGGER.warn("[AsyncBankSystemCommandHandler] " + msg);
    }
    private static void debug(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[AsyncBankSystemCommandHandler] " + msg);
    }
}
