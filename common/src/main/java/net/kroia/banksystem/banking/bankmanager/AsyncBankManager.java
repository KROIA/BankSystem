package net.kroia.banksystem.banking.bankmanager;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.api.bank.IAsyncBank;
import net.kroia.banksystem.api.bank.ISyncServerBank;
import net.kroia.banksystem.api.bankaccount.IAsyncBankAccount;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.IAsyncBankManager;
import net.kroia.banksystem.api.bankmanager.IServerBankManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bank.AsyncBank;
import net.kroia.banksystem.banking.bankaccount.AsyncBankAccount;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankManagerData;
import net.kroia.banksystem.banking.clientdata.ItemInfoData;
import net.kroia.banksystem.networking.multi_server.TransferStatusRequest;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MultiServerUtils;
import net.kroia.banksystem.util.async_function_forwarding.AsyncForwardingRequest;
import net.kroia.banksystem.util.async_function_forwarding.AsyncFunctionDataCodecs;
import net.kroia.banksystem.util.async_function_forwarding.AsyncFunctionInputData;
import net.kroia.banksystem.util.async_function_forwarding.AsyncFunctionOutputData;
import net.kroia.modutilities.ServerPlayerUtilities;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The AsyncBankManager is used to forward the methods to a server or master server
 */
public class AsyncBankManager implements IAsyncBankManager {
    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    public static void setBackend(BankSystemModBackend.Instances backend) {
        BACKEND_INSTANCES = backend;
        AsyncBankAccount.setBackend(backend);
    }
    private final boolean isClientSide;

    private AsyncBankManager(boolean clientSide) {
        this.isClientSide = clientSide;
    }

    public static AsyncBankManager createClientManager()
    {
        return new AsyncBankManager(true);
    }
    public static AsyncBankManager createSlaveServerManager()
    {
        return new AsyncBankManager(false);
    }

    private AsyncBankAccount createBankAccount(int accountNr)
    {
        return AsyncBankAccount.createBankAccount(accountNr, isClientSide);
    }
    private AsyncBank createBank(int accountNr, ItemID itemID)
    {
        return AsyncBank.createBank(accountNr, itemID, isClientSide);
    }


    /**
     * Enumeration to specify each function that can be forwarded
     */
    public enum FunctionType
    {
        GetBankManagerDataAsync,
        GetBankManagerUserMapDataAsync,
        GetBankManagerBankAccountsDataAsync,
        SetBanksystemAdminModeAsync,
        IsBanksystemAdminAsync,
        IsSlaveServerTrustedAsync,
        GetAllowedItemsAsync,
        GetBlacklistedItemsAsync,
        GetItemInfoDataAsync,
        AddUserAsync_1,
        RemoveUserAsync,
        UserExistsAsync,
        GetUserByUUIDAsync,
        GetUserByNameAsync,
        BankAccountExistsAsync,
        BankAccountHasBankAsync,
        GetBankAccountDataAsync,
        //CreatePersonalBankAccountAsync,
        CreatePersonalBankAccountGetAccountNrAsync_1,
        CreatePersonalBankAccountGetAccountNrAsync_2,
        GetPersonalBankAccountNrAsync_1,
        GetPersonalBankAccountNrAsync_2,
        //CreateBankAccountAsync,
        CreateBankAccountGetAccountNrAsync,
        GetBankAccountNrByNameAsync,
        //GetBankAccountAsync,
        //GetBankAccountsAsync_1,
        GetBankAccountNumbersAsync_1,
        GetBankAccountNumbersAsync_2,
        GetBankAccountsDataAsync_1,
        //GetBankAccountsAsync_2,
        GetBankAccountsDataAsync_2,
        //GetPersonalBankAccountAsync_1,
        GetPersonalBankAccountDataAsync_1,
        //GetPersonalBankAccountAsync_2,
        GetPersonalBankAccountDataAsync_2,
        //GetOrCreatePersonalBankAccountAsync_1,
        //GetOrCreatePersonalBankAccountAsync_2,
        UserHasPersonalBankAccountAsync,
        DeleteBankAccountAsync,
        PersonalBankExistsAsync_1,
        PersonalBankExistsAsync_2,
        //GetPersonalBankAsync_1,
        //GetPersonalBankAsync_2,
        GetOrCreatePersonalBankAsync_1,
        GetOrCreatePersonalBankAsync_2,
        IsItemIDAllowedAsync,
        AllowItemIDAsync,
        DisallowItemIDAsync,
        IsItemIDBlacklistedAsync,
        GetItemFractionScaleFactorAsync,
        GetRealMoneyCirculationAsync,
        GetRealLockedMoneyCirculationAsync,
        GetRealItemCirculationAsync,
        GetRealLockedItemCirculationAsync,
        GetCirculationDataJsonAsync,
        GetCirculationDataJsonStringAsync,
        ToJsonAsync,
        ToJsonStringAsync,
        OnPlayerJoinAsync,
        OnPlayerLeaveAsync, // BS-385
        OnPastPlayerJoinAsync, // BS-381
        IsAccountFrozenAsync
    }




    /**
     * Map of codec pairs for each function
     * If a codec is set to null, that means the argument is not available.
     *      -> inputParamsCodec  == null: The function does not take any parameters
     *      -> outputParamsCodec == null: The function does not return any value
     */
    public static final Map<FunctionType, AsyncFunctionDataCodecs> codecs = new HashMap<>(){{
        put(FunctionType.GetBankManagerDataAsync,                   new AsyncFunctionDataCodecs(null, BankManagerData.STREAM_CODEC));
        put(FunctionType.GetBankManagerUserMapDataAsync,            new AsyncFunctionDataCodecs(null, BankManagerData.UserMapData.STREAM_CODEC));
        put(FunctionType.GetBankManagerBankAccountsDataAsync,       new AsyncFunctionDataCodecs(null, BankManagerData.BankAccountsData.STREAM_CODEC));
        put(FunctionType.SetBanksystemAdminModeAsync,               new AsyncFunctionDataCodecs(ParamGroup_UUID_bool.STREAM_CODEC, ByteBufCodecs.BOOL.cast()));
        put(FunctionType.IsBanksystemAdminAsync,				    new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(),ByteBufCodecs.BOOL.cast()));
        put(FunctionType.IsSlaveServerTrustedAsync,				    new AsyncFunctionDataCodecs(ByteBufCodecs.STRING_UTF8.cast(), ByteBufCodecs.BOOL.cast()));
        put(FunctionType.GetAllowedItemsAsync,					    new AsyncFunctionDataCodecs(null, ExtraCodecUtils.listStreamCodec(ItemID.STREAM_CODEC)));
        put(FunctionType.GetBlacklistedItemsAsync,				    new AsyncFunctionDataCodecs(null, ExtraCodecUtils.listStreamCodec(ItemID.STREAM_CODEC)));
        put(FunctionType.GetItemInfoDataAsync,					    new AsyncFunctionDataCodecs(ItemID.STREAM_CODEC, ItemInfoData.STREAM_CODEC));
        put(FunctionType.AddUserAsync_1,						    new AsyncFunctionDataCodecs(ParamGroup_UUID_String.STREAM_CODEC, null));
        //put(FunctionType.AddUserAsync_2,						    new AsyncFunctionDataCodecs(null, null));
        //put(FunctionType.AddUserAsync_3,						    new AsyncFunctionDataCodecs(null, null));
        put(FunctionType.RemoveUserAsync,						    new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(), ByteBufCodecs.BOOL.cast()));
        put(FunctionType.UserExistsAsync,						    new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(), ByteBufCodecs.BOOL.cast()));
        put(FunctionType.GetUserByUUIDAsync,					    new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(), User.STREAM_CODEC));
        put(FunctionType.GetUserByNameAsync,					    new AsyncFunctionDataCodecs(ByteBufCodecs.STRING_UTF8.cast(), User.STREAM_CODEC));
        put(FunctionType.BankAccountExistsAsync,					new AsyncFunctionDataCodecs(ByteBufCodecs.INT.cast(), ByteBufCodecs.BOOL.cast()));
        put(FunctionType.BankAccountHasBankAsync,					new AsyncFunctionDataCodecs(ParamGroup_int_ItemID.STREAM_CODEC, ByteBufCodecs.BOOL.cast()));
        put(FunctionType.GetBankAccountDataAsync,					new AsyncFunctionDataCodecs(ByteBufCodecs.INT.cast(), BankAccountData.STREAM_CODEC));
        //put(FunctionType.CreatePersonalBankAccountAsync,		    new AsyncFunctionDataCodecs(null, null));
        put(FunctionType.CreatePersonalBankAccountGetAccountNrAsync_1,new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(), ByteBufCodecs.INT.cast()));
        put(FunctionType.CreatePersonalBankAccountGetAccountNrAsync_2,new AsyncFunctionDataCodecs(ByteBufCodecs.STRING_UTF8.cast(), ByteBufCodecs.INT.cast()));
        put(FunctionType.GetPersonalBankAccountNrAsync_1,           new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(), ByteBufCodecs.INT.cast()));
        put(FunctionType.GetPersonalBankAccountNrAsync_2,           new AsyncFunctionDataCodecs(ByteBufCodecs.STRING_UTF8.cast(), ByteBufCodecs.INT.cast()));
        //put(FunctionType.CreateBankAccountAsync,				    new AsyncFunctionDataCodecs(null, null));
        put(FunctionType.CreateBankAccountGetAccountNrAsync,		new AsyncFunctionDataCodecs(ByteBufCodecs.STRING_UTF8.cast(), ByteBufCodecs.INT.cast()));
        put(FunctionType.GetBankAccountNrByNameAsync,		        new AsyncFunctionDataCodecs(ByteBufCodecs.STRING_UTF8.cast(), ByteBufCodecs.INT.cast()));
        //put(FunctionType.GetBankAccountAsync,					    new AsyncFunctionDataCodecs(null, null));
        //put(FunctionType.GetBankAccountsAsync_1,				    new AsyncFunctionDataCodecs(null, null));
        put(FunctionType.GetBankAccountNumbersAsync_1,				new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(), ExtraCodecUtils.listStreamCodec(ByteBufCodecs.INT.cast())));
        put(FunctionType.GetBankAccountNumbersAsync_2,				new AsyncFunctionDataCodecs(ItemID.STREAM_CODEC, ExtraCodecUtils.listStreamCodec(ByteBufCodecs.INT.cast())));
        put(FunctionType.GetBankAccountsDataAsync_1,				    new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(), ExtraCodecUtils.listStreamCodec(BankAccountData.STREAM_CODEC)));
        //put(FunctionType.GetBankAccountsAsync_2,				    new AsyncFunctionDataCodecs(null, null));
        put(FunctionType.GetBankAccountsDataAsync_2,				new AsyncFunctionDataCodecs(ItemID.STREAM_CODEC, ExtraCodecUtils.listStreamCodec(BankAccountData.STREAM_CODEC)));
        //put(FunctionType.GetPersonalBankAccountAsync_1,			    new AsyncFunctionDataCodecs(null, null));
        put(FunctionType.GetPersonalBankAccountDataAsync_1,			    new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(), BankAccountData.STREAM_CODEC));
        //put(FunctionType.GetPersonalBankAccountAsync_2,			    new AsyncFunctionDataCodecs(null, null));
        put(FunctionType.GetPersonalBankAccountDataAsync_2,			    new AsyncFunctionDataCodecs(ByteBufCodecs.STRING_UTF8.cast(), BankAccountData.STREAM_CODEC));
        //put(FunctionType.GetOrCreatePersonalBankAccountAsync_1,	    new AsyncFunctionDataCodecs(null, null));
        //put(FunctionType.GetOrCreatePersonalBankAccountAsync_2,	    new AsyncFunctionDataCodecs(null, null));
        put(FunctionType.UserHasPersonalBankAccountAsync,		    new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(), ByteBufCodecs.BOOL.cast()));
        put(FunctionType.DeleteBankAccountAsync,				    new AsyncFunctionDataCodecs(ByteBufCodecs.INT.cast(), ByteBufCodecs.BOOL.cast()));
        put(FunctionType.PersonalBankExistsAsync_1,				    new AsyncFunctionDataCodecs(ParamGroup_UUID_ItemID.STREAM_CODEC, ByteBufCodecs.BOOL.cast()));
        put(FunctionType.PersonalBankExistsAsync_2,				    new AsyncFunctionDataCodecs(ParamGroup_String_ItemID.STREAM_CODEC, ByteBufCodecs.BOOL.cast()));
        //put(FunctionType.GetPersonalBankAsync_1,				    new AsyncFunctionDataCodecs(null, null));
        //put(FunctionType.GetPersonalBankAsync_2,				    new AsyncFunctionDataCodecs(null, null));
        put(FunctionType.GetOrCreatePersonalBankAsync_1,		    new AsyncFunctionDataCodecs(ParamGroup_UUID_ItemID.STREAM_CODEC, ByteBufCodecs.INT.cast()));
        put(FunctionType.GetOrCreatePersonalBankAsync_2,		    new AsyncFunctionDataCodecs(ParamGroup_String_ItemID.STREAM_CODEC, ByteBufCodecs.INT.cast()));
        put(FunctionType.IsItemIDAllowedAsync,					    new AsyncFunctionDataCodecs(ItemID.STREAM_CODEC, ByteBufCodecs.BOOL.cast()));
        put(FunctionType.AllowItemIDAsync,						    new AsyncFunctionDataCodecs(ItemID.STREAM_CODEC, ByteBufCodecs.BOOL.cast()));
        put(FunctionType.DisallowItemIDAsync,					    new AsyncFunctionDataCodecs(ItemID.STREAM_CODEC, ByteBufCodecs.BOOL.cast()));
        put(FunctionType.IsItemIDBlacklistedAsync,				    new AsyncFunctionDataCodecs(ItemID.STREAM_CODEC, ByteBufCodecs.BOOL.cast()));
        put(FunctionType.GetItemFractionScaleFactorAsync,			new AsyncFunctionDataCodecs(null, ByteBufCodecs.INT.cast()));
        put(FunctionType.GetRealMoneyCirculationAsync,			    new AsyncFunctionDataCodecs(null, ByteBufCodecs.DOUBLE.cast()));
        put(FunctionType.GetRealLockedMoneyCirculationAsync,	    new AsyncFunctionDataCodecs(null, ByteBufCodecs.DOUBLE.cast()));
        put(FunctionType.GetRealItemCirculationAsync,			    new AsyncFunctionDataCodecs(ItemID.STREAM_CODEC, ByteBufCodecs.DOUBLE.cast()));
        put(FunctionType.GetRealLockedItemCirculationAsync,		    new AsyncFunctionDataCodecs(ItemID.STREAM_CODEC, ByteBufCodecs.DOUBLE.cast()));
        put(FunctionType.GetCirculationDataJsonAsync,			    new AsyncFunctionDataCodecs(null, ExtraCodecUtils.JSON_ELEMENT_CODEC));
        put(FunctionType.GetCirculationDataJsonStringAsync,		    new AsyncFunctionDataCodecs(null, ByteBufCodecs.STRING_UTF8.cast()));
        put(FunctionType.ToJsonAsync,							    new AsyncFunctionDataCodecs(null, ExtraCodecUtils.JSON_ELEMENT_CODEC));
        put(FunctionType.ToJsonStringAsync,						    new AsyncFunctionDataCodecs(null, ByteBufCodecs.STRING_UTF8.cast()));
        put(FunctionType.IsAccountFrozenAsync,                      new AsyncFunctionDataCodecs(ByteBufCodecs.INT.cast(), ByteBufCodecs.BOOL.cast()));
        put(FunctionType.OnPlayerJoinAsync,						    new AsyncFunctionDataCodecs( ParamGroup_UUID_String.STREAM_CODEC, null));
        put(FunctionType.OnPlayerLeaveAsync,						    new AsyncFunctionDataCodecs(UUIDUtil.STREAM_CODEC.cast(), null));
        put(FunctionType.OnPastPlayerJoinAsync,						    new AsyncFunctionDataCodecs( ParamGroup_UUID_String.STREAM_CODEC, null));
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
        public static <T> InputData of(FunctionType functionType, T result)
        {
            return (InputData) AsyncFunctionInputData.of(codecs.get(functionType).inputParamsCodec, functionType, result, InputData::new);
        }
        public static InputData of(FunctionType functionType)
        {
            return (InputData) AsyncFunctionInputData.of(functionType, InputData::new);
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

        @Override
        public CompletableFuture<OutputData> sendRequestToServer(InputData input)
        {
            if(BankSystemMod.ENABLE_DEV_FEATURES && AsyncForwardingRequest.DEBUG_ENABLE_LOGS)
                info("Sending request to server for function: "+input.function.toString());
            return super.sendRequestToServer(input);
        }

        /** Task #109: ledger actor for a forwarded call; admins are recorded as ADMIN. */
        private net.kroia.banksystem.api.ledger.LedgerActor ledgerActor(@Nullable UUID playerSender) {
            if (playerSender == null) return net.kroia.banksystem.api.ledger.LedgerActor.system();
            return playerIsAdmin(playerSender)
                    ? net.kroia.banksystem.banking.ledger.TransactionLedger.admin(playerSender)
                    : net.kroia.banksystem.banking.ledger.TransactionLedger.player(playerSender);
        }

        /**
         * Gets called by the Request handler on the master side
         * @param input the input data provided by the function call
         * @param playerSender the player. If null, no player has sent the request (server only request)
         * @return the response data future for to send back to the requestor
         */
        @Override
        public CompletableFuture<OutputData> handleOnMasterServer(InputData input, String slaveID, @Nullable UUID playerSender) {
            String playerInfo = "";
            String playerName = "";
            if(playerSender != null) {
                playerName = tryGetPlayerName(playerSender);
                playerInfo = " from player: " + playerName;
            }
            if(!isRequestAllowed(input, slaveID, playerSender, playerName))
                return CompletableFuture.completedFuture(OutputData.of(input.function));

            if(BankSystemMod.ENABLE_DEV_FEATURES && AsyncForwardingRequest.DEBUG_ENABLE_LOGS)
                info("Received request to handle on master server for function: "+input.function.toString() + playerInfo);
            IServerBankManager bankManager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
            if(bankManager == null) {
                if(BACKEND_INSTANCES.isSlaveServer)
                {
                    throw new RuntimeException("[AsyncBankManager]: This server is configured to be a slave server but the slave seems not to be connected to its master.\n" +
                            "This server instance has no IServerBankManager!");
                }
                throw new RuntimeException("Server bank manager not found");
            }

            // Task #103: account-data reads. Members get their own accounts; BankSystem admins and
            // server-internal calls (null sender) get everything, but never through an untrusted
            // slave, which can forge the sender UUID.
            boolean fullRead = isFullRead(playerSender, slaveID);
            java.util.function.Predicate<BankAccountData> canRead =
                    d -> d != null && (fullRead || d.hasUser(playerSender));


            return CompletableFuture.completedFuture(switch (input.function) {
                case FunctionType.GetBankManagerDataAsync -> {
                    BankManagerData data = bankManager.getBankManagerData();
                    yield OutputData.of(input.function, fullRead ? data : data.namesOnly());
                }
                case FunctionType.GetBankManagerUserMapDataAsync -> {
                    BankManagerData.UserMapData data = bankManager.getBankManagerUserMapData();
                    yield OutputData.of(input.function, fullRead ? data : data.namesOnly());
                }
                case FunctionType.GetBankManagerBankAccountsDataAsync -> {
                    Map<Integer, BankAccountData> accounts = new HashMap<>(bankManager.getBankManagerBankAccountsData().bankAccountMap());
                    accounts.values().removeIf(canRead.negate());
                    yield OutputData.of(input.function, new BankManagerData.BankAccountsData(accounts));
                }
                case FunctionType.SetBanksystemAdminModeAsync -> {
                    ParamGroup_UUID_bool param = input.decodeParams();
                    ServerPlayer serverPlayer = playerSender != null ? ServerPlayerUtilities.getOnlinePlayer(playerSender) : null;
                    if(serverPlayer != null && net.kroia.modutilities.PermissionCompat.hasPermission(serverPlayer, net.kroia.banksystem.util.BankSystemPermissions.ADMIN_MODE, net.kroia.banksystem.util.BankSystemPermissions.FALLBACK_LEVEL)) {
                        yield OutputData.of(input.function, net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(net.kroia.banksystem.banking.ledger.TransactionLedger.admin(playerSender), // BS-257
                                () -> bankManager.setBanksystemAdminMode(param.uuid, param.bool)));
                    }
                    // Task #107: permission sync from a slave. Server-internal (null sender), only from a
                    // TRUSTED slave (untrusted ones are already refused by isRequestAllowed; checked again
                    // here) and only while the master's own Integrations.SYNC_ADMIN_FLAG_WITH_PERMISSION is on.
                    if(playerSender == null && !slaveID.isEmpty() && !isFromUntrustedSlave(slaveID)
                            && net.kroia.banksystem.util.AdminFlagSync.isEnabled()) {
                        boolean changed = bankManager.isBanksystemAdmin(param.uuid) != param.bool;
                        boolean ok = net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(new net.kroia.banksystem.api.ledger.LedgerActor(null, "LuckPerms via slave " + slaveID,
                                net.kroia.banksystem.api.ledger.LedgerActor.Source.SYSTEM), () -> bankManager.setBanksystemAdminMode(param.uuid, param.bool)); // BS-257
                        if(ok && changed)
                            BACKEND_INSTANCES.LOGGER.info("BankSystem admin flag of " + tryGetPlayerName(param.uuid) + " set to "
                                    + param.bool + " (permission sync from slave '" + slaveID + "')");
                        yield OutputData.of(input.function, ok);
                    }
                    yield OutputData.of(input.function, false);
                }
                case FunctionType.IsBanksystemAdminAsync -> {
                    // Task #104: a player may ask about themselves; any other UUID needs a full reader.
                    UUID subject = input.decodeParams();
                    yield OutputData.of(input.function,
                            isSelfOrFullRead(playerSender, subject, fullRead) && bankManager.isBanksystemAdmin(subject));
                }
                case FunctionType.IsSlaveServerTrustedAsync -> {
                    // Task #105: an empty id asks about the server this request came through
                    // (master / singleplayer: trusted; slave: the master's trust list).
                    String id = input.decodeParams();
                    yield OutputData.of(input.function, id.isEmpty() ? !isFromUntrustedSlave(slaveID) : bankManager.isSlaveServerTrusted(id));
                }
                case FunctionType.GetAllowedItemsAsync -> OutputData.of(input.function, bankManager.getAllowedItems());
                case FunctionType.GetBlacklistedItemsAsync -> OutputData.of(input.function, bankManager.getBlacklistedItems());
                case FunctionType.GetItemInfoDataAsync -> OutputData.of(input.function, bankManager.getItemInfoData(input.decodeParams()));
                case FunctionType.AddUserAsync_1 -> {
                    ParamGroup_UUID_String param = input.decodeParams();
                    bankManager.addUser(param.uuid, param.string);
                    yield OutputData.of(input.function);
                }
                case FunctionType.RemoveUserAsync -> {
                    UUID removed = input.decodeParams();
                    yield OutputData.of(input.function, net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(ledgerActor(playerSender),
                            () -> bankManager.removeUser(removed)));
                }
                case FunctionType.UserExistsAsync -> OutputData.of(input.function, bankManager.userExists(input.decodeParams()));
                case FunctionType.GetUserByUUIDAsync -> userResult(input.function, bankManager.getUserByUUID(input.decodeParams()), playerSender, fullRead);
                case FunctionType.GetUserByNameAsync -> userResult(input.function, bankManager.getUserByName(input.decodeParams()), playerSender, fullRead);
                case FunctionType.BankAccountExistsAsync -> OutputData.of(input.function, bankManager.bankAccountExists(input.decodeParams()));
                // Task #144: frozen state, bank slots and personal account numbers only for readers of that account.
                case FunctionType.IsAccountFrozenAsync -> {
                    int accountNr = input.decodeParams();
                    yield OutputData.of(input.function, canReadAccount(playerSender, slaveID, bankManager.getBankAccount(accountNr))
                            && bankManager.isAccountFrozen(accountNr));
                }
                case FunctionType.BankAccountHasBankAsync -> {
                    ParamGroup_int_ItemID  param = input.decodeParams();
                    yield OutputData.of(input.function, canReadAccount(playerSender, slaveID, bankManager.getBankAccount(param.integer))
                            && bankManager.bankAccountHasBank(param.integer, param.itemID));
                }
                case FunctionType.GetBankAccountDataAsync -> readable(input.function, bankManager.getBankAccountData(input.decodeParams()), canRead);
                //case FunctionType.CreatePersonalBankAccountAsync -> OutputData.of(input.function, bankManager.createPersonalBankAccount(input.decodeParams()));
                case FunctionType.CreatePersonalBankAccountGetAccountNrAsync_1 -> OutputData.of(input.function, bankManager.createPersonalBankAccountGetAccountNr((UUID)input.decodeParams()));
                case FunctionType.CreatePersonalBankAccountGetAccountNrAsync_2 -> OutputData.of(input.function, bankManager.createPersonalBankAccountGetAccountNr((String)input.decodeParams()));
                case FunctionType.GetPersonalBankAccountNrAsync_1 -> OutputData.of(input.function, readableNr(playerSender, slaveID, bankManager.getPersonalBankAccount((UUID)input.decodeParams())));
                case FunctionType.GetPersonalBankAccountNrAsync_2 -> OutputData.of(input.function, readableNr(playerSender, slaveID, bankManager.getPersonalBankAccount((String)input.decodeParams())));
                //case FunctionType.CreateBankAccountAsync -> OutputData.of(input.function, bankManager.createBankAccount(input.decodeParams()));
                case FunctionType.CreateBankAccountGetAccountNrAsync -> OutputData.of(input.function, bankManager.createBankAccountGetAccountNr(input.decodeParams()));
                case FunctionType.GetBankAccountNrByNameAsync -> {
                    IServerBankAccount acc = bankManager.getBankAccountByName(input.decodeParams());
                    yield OutputData.of(input.function, acc != null ? acc.getAccountNumber() : ServerBankAccount.INVALID_ACCOUNT_NUMBER);
                }
                //case FunctionType.GetBankAccountAsync -> OutputData.of(input.function, bankManager.getBankAccount(input.decodeParams()));
                //case FunctionType.GetBankAccountsAsync_1 -> OutputData.of(input.function, bankManager. );
                // Task #104: another user's account numbers only for full readers; otherwise the caller's own accounts.
                case FunctionType.GetBankAccountNumbersAsync_1 -> {
                    UUID subject = input.decodeParams();
                    List<Integer> numbers = bankManager.getBankAccountNumbers(subject);
                    yield OutputData.of(input.function, isSelfOrFullRead(playerSender, subject, fullRead)
                            ? numbers : memberAccounts(numbers, bankManager, playerSender));
                }
                case FunctionType.GetBankAccountNumbersAsync_2 -> {
                    List<Integer> numbers = bankManager.getBankAccountNumbers((ItemID)input.decodeParams());
                    yield OutputData.of(input.function, fullRead ? numbers : memberAccounts(numbers, bankManager, playerSender));
                }
                case FunctionType.GetBankAccountsDataAsync_1 -> OutputData.of(input.function, bankManager.getBankAccountsData((UUID)input.decodeParams()).stream().filter(canRead).toList());
                //case FunctionType.GetBankAccountsAsync_2 -> OutputData.of(input.function, bankManager. );
                case FunctionType.GetBankAccountsDataAsync_2 -> OutputData.of(input.function, bankManager.getBankAccountsData((ItemID)input.decodeParams()).stream().filter(canRead).toList());
                //case FunctionType.GetPersonalBankAccountAsync_1 -> OutputData.of(input.function, bankManager. );
                case FunctionType.GetPersonalBankAccountDataAsync_1 -> readable(input.function, bankManager.getPersonalBankAccountData((UUID)input.decodeParams()), canRead);
                //case FunctionType.GetPersonalBankAccountAsync_2 -> OutputData.of(input.function, bankManager. );
                case FunctionType.GetPersonalBankAccountDataAsync_2 -> readable(input.function, bankManager.getPersonalBankAccountData((String)input.decodeParams()), canRead);
                //case FunctionType.GetOrCreatePersonalBankAccountAsync_1 -> OutputData.of(input.function, bankManager. );
                //case FunctionType.GetOrCreatePersonalBankAccountAsync_2 -> OutputData.of(input.function, bankManager. );
                case FunctionType.UserHasPersonalBankAccountAsync -> OutputData.of(input.function,
                        readableNr(playerSender, slaveID, bankManager.getPersonalBankAccount((UUID)input.decodeParams())) != ServerBankAccount.INVALID_ACCOUNT_NUMBER);
                case FunctionType.DeleteBankAccountAsync -> {
                    int bankAccountNr = input.decodeParams();
                    if(playerSender != null)
                    {
                        IServerBankAccount bankAccount = bankManager.getBankAccount(bankAccountNr);
                        if(bankAccount == null)
                            yield OutputData.of(input.function);
                        boolean admin = bankManager.isBanksystemAdmin(playerSender);
                        if(!admin && !bankAccount.hasPermission(playerSender, BankPermission.MANAGE))
                            yield OutputData.of(input.function);
                        if(!admin && bankManager.isAccountFrozen(bankAccountNr)) {
                            // the assets of an account under review are not destroyed by its members
                            net.kroia.banksystem.networking.multi_server.ClientConsoleMessagePacket.sendRefusalFromMaster(playerSender,
                                    net.kroia.banksystem.util.BankSystemTextMessages.getDeleteFrozenAccountMessage(bankAccountNr));
                            yield OutputData.of(input.function, false);
                        }
                    }
                    if(playerSender != null && !net.kroia.banksystem.integration.stockmarket.StockMarketBridge.isAccountDataReadable()) // BS-382: refused below
                        net.kroia.banksystem.networking.multi_server.ClientConsoleMessagePacket.sendRefusalFromMaster(playerSender,
                                net.kroia.banksystem.util.BankSystemTextMessages.getDeleteStockMarketUnreadMessage(bankAccountNr));
                    yield OutputData.of(input.function, net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(ledgerActor(playerSender),
                            () -> bankManager.deleteBankAccount(bankAccountNr)));
                }
                case FunctionType.PersonalBankExistsAsync_1 -> {
                    ParamGroup_UUID_ItemID param = input.decodeParams();
                    yield OutputData.of(input.function, readableNr(playerSender, slaveID, bankManager.getPersonalBankAccount(param.uuid)) != ServerBankAccount.INVALID_ACCOUNT_NUMBER
                            && bankManager.personalBankExists(param.uuid, param.itemID));
                }
                case FunctionType.PersonalBankExistsAsync_2 -> {
                    ParamGroup_String_ItemID param = input.decodeParams();
                    yield OutputData.of(input.function, readableNr(playerSender, slaveID, bankManager.getPersonalBankAccount(param.string)) != ServerBankAccount.INVALID_ACCOUNT_NUMBER
                            && bankManager.personalBankExists(param.string, param.itemID));
                }
                //case FunctionType.GetPersonalBankAsync_1 -> OutputData.of(input.function, bankManager.);
                //case FunctionType.GetPersonalBankAsync_2 -> OutputData.of(input.function, bankManager. );
                case FunctionType.GetOrCreatePersonalBankAsync_1 -> {
                    ParamGroup_UUID_ItemID param = input.decodeParams();
                    ISyncServerBank bank = bankManager.getOrCreatePersonalBank(param.uuid, param.itemID);
                    yield OutputData.of(input.function, (bank != null)?bankManager.getPersonalBankAccount(param.uuid()).getAccountNumber(): 0);
                }
                case FunctionType.GetOrCreatePersonalBankAsync_2 -> {
                    ParamGroup_String_ItemID param = input.decodeParams();
                    ISyncServerBank bank = bankManager.getOrCreatePersonalBank(param.string, param.itemID);
                    yield OutputData.of(input.function, (bank != null)?bankManager.getPersonalBankAccount(param.string).getAccountNumber(): 0);
                }
                case FunctionType.IsItemIDAllowedAsync -> OutputData.of(input.function, bankManager.isItemIDAllowed(input.decodeParams()));
                case FunctionType.AllowItemIDAsync -> {
                    if(playerSender != null)
                    {
                        if(!bankManager.isBanksystemAdmin(playerSender))
                            yield OutputData.of(input.function);
                    }
                    ItemID allowed = input.decodeParams();
                    yield OutputData.of(input.function, net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(ledgerActor(playerSender), // BS-257
                            () -> bankManager.allowItemID(allowed)));
                }
                case FunctionType.DisallowItemIDAsync -> {
                    if(playerSender != null)
                    {
                        if(!bankManager.isBanksystemAdmin(playerSender))
                            yield OutputData.of(input.function);
                    }
                    ItemID disallowed = input.decodeParams();
                    yield OutputData.of(input.function, net.kroia.banksystem.banking.ledger.TransactionLedger.withActor(ledgerActor(playerSender),
                            () -> bankManager.disallowItemID(disallowed)));
                }
                case FunctionType.IsItemIDBlacklistedAsync -> OutputData.of(input.function, bankManager.isItemIDBlacklisted(input.decodeParams()) );
                case FunctionType.GetItemFractionScaleFactorAsync -> OutputData.of(input.function, bankManager.getItemFractionScaleFactor());
                // Task #104: circulation is aggregate public statistics, ungated (see ServerBankManager).
                case FunctionType.GetRealMoneyCirculationAsync -> OutputData.of(input.function, bankManager.getRealMoneyCirculation() );
                case FunctionType.GetRealLockedMoneyCirculationAsync -> OutputData.of(input.function, bankManager.getRealLockedMoneyCirculation() );
                case FunctionType.GetRealItemCirculationAsync -> OutputData.of(input.function, bankManager.getRealItemCirculation(input.decodeParams()) );
                case FunctionType.GetRealLockedItemCirculationAsync -> OutputData.of(input.function, bankManager.getRealLockedItemCirculation(input.decodeParams()) );
                case FunctionType.GetCirculationDataJsonAsync -> OutputData.of(input.function, bankManager.getCirculationDataJson() );
                case FunctionType.GetCirculationDataJsonStringAsync -> OutputData.of(input.function, bankManager.getCirculationDataJsonString() );
                // Task #104: full dump of all users and accounts: full readers only.
                case FunctionType.ToJsonAsync -> fullRead ? OutputData.of(input.function, bankManager.toJson()) : OutputData.of(input.function);
                case FunctionType.ToJsonStringAsync -> fullRead ? OutputData.of(input.function, bankManager.toJsonString()) : OutputData.of(input.function);
                case FunctionType.OnPastPlayerJoinAsync -> {
                    ParamGroup_UUID_String  param = input.decodeParams();
                    ((ServerBankManager) bankManager).onPastPlayerJoin(param.uuid, param.string, slaveID);
                    yield OutputData.of(input.function);
                }
                case FunctionType.OnPlayerLeaveAsync -> {
                    ((ServerBankManager) bankManager).onPlayerLeave(input.decodeParams(), slaveID);
                    yield OutputData.of(input.function);
                }
                case FunctionType.OnPlayerJoinAsync -> {
                    ParamGroup_UUID_String  param = input.decodeParams();
                    ((ServerBankManager) bankManager).onPlayerJoin(param.uuid, param.string, slaveID);
                    yield OutputData.of(input.function);
                }

            });
        }


        /** Task #104: the full user for themselves or a full reader, else names only (no admin flag, no custom data). */
        private static OutputData userResult(FunctionType function, @Nullable User user, @Nullable UUID playerSender, boolean fullRead) {
            if (user == null)
                return OutputData.of(function);
            return OutputData.of(function, isSelfOrFullRead(playerSender, user.getUUID(), fullRead) ? user : user.namesOnly());
        }

        /**
         * Task #144: the personal account's number if the caller may read it, else INVALID_ACCOUNT_NUMBER. A player
         * needs to be a member or an admin. Server-side calls (null sender) are answered from any slave: an untrusted
         * slave could name the owner as sender anyway (documented member-read trade-off), and slave items and blocks
         * look up their own player's account this way (banking software, legacy download blocks).
         */
        private int readableNr(@Nullable UUID playerSender, String slaveID, @Nullable IServerBankAccount account) {
            return account != null && (playerSender == null || canReadAccount(playerSender, slaveID, account))
                    ? account.getAccountNumber() : ServerBankAccount.INVALID_ACCOUNT_NUMBER;
        }

        /** Task #104: the account numbers the caller is a member of. */
        private static List<Integer> memberAccounts(List<Integer> numbers, IServerBankManager bankManager, @Nullable UUID playerSender) {
            if (numbers == null || playerSender == null)
                return new ArrayList<>();
            List<Integer> result = new ArrayList<>();
            for (Integer nr : numbers) {
                IServerBankAccount account = bankManager.getBankAccount(nr);
                if (account != null && account.hasUser(playerSender))
                    result.add(nr);
            }
            return result;
        }

        /** Task #103: the account data if readable, else an empty result the caller decodes as null. */
        private static OutputData readable(FunctionType function, @Nullable BankAccountData data,
                                           java.util.function.Predicate<BankAccountData> canRead) {
            return canRead.test(data) ? OutputData.of(function, data) : OutputData.of(function);
        }

        @Override
        protected boolean isAllowedToCallByClient(InputData input)
        {
            return switch (input.function) {
                case FunctionType.GetBankManagerDataAsync,
                     FunctionType.GetBankManagerUserMapDataAsync,
                     FunctionType.GetBankManagerBankAccountsDataAsync,
                     FunctionType.IsBanksystemAdminAsync,
                     FunctionType.IsSlaveServerTrustedAsync,
                     FunctionType.GetAllowedItemsAsync,
                     FunctionType.GetBlacklistedItemsAsync,
                     FunctionType.GetItemInfoDataAsync,
                     FunctionType.UserExistsAsync,
                     FunctionType.GetUserByUUIDAsync,
                     FunctionType.GetUserByNameAsync,
                     FunctionType.BankAccountExistsAsync,
                     FunctionType.IsAccountFrozenAsync,
                     FunctionType.BankAccountHasBankAsync,
                     FunctionType.GetBankAccountDataAsync,
                     FunctionType.GetPersonalBankAccountNrAsync_1,
                     FunctionType.GetPersonalBankAccountNrAsync_2,
                     FunctionType.GetBankAccountNumbersAsync_1,
                     FunctionType.GetBankAccountNumbersAsync_2,
                     FunctionType.GetBankAccountsDataAsync_1,
                     FunctionType.GetBankAccountsDataAsync_2,
                     FunctionType.GetPersonalBankAccountDataAsync_1,
                     FunctionType.GetPersonalBankAccountDataAsync_2,
                     FunctionType.UserHasPersonalBankAccountAsync,
                     FunctionType.DeleteBankAccountAsync,
                     FunctionType.PersonalBankExistsAsync_1,
                     FunctionType.PersonalBankExistsAsync_2,
                     FunctionType.IsItemIDAllowedAsync,
                     FunctionType.AllowItemIDAsync,
                     FunctionType.DisallowItemIDAsync,
                     FunctionType.IsItemIDBlacklistedAsync,
                     FunctionType.GetItemFractionScaleFactorAsync,
                     FunctionType.GetRealMoneyCirculationAsync,
                     FunctionType.GetRealLockedMoneyCirculationAsync,
                     FunctionType.GetRealItemCirculationAsync,
                     FunctionType.GetRealLockedItemCirculationAsync,
                     FunctionType.GetCirculationDataJsonAsync,
                     FunctionType.GetCirculationDataJsonStringAsync,
                     FunctionType.ToJsonAsync,
                     FunctionType.ToJsonStringAsync -> true;

                default -> false;
            };
        }
        @Override
        protected boolean isAllowedToCallByUntrustedSlaveServer(InputData input) {
            return switch (input.function) {
                case FunctionType.GetBankManagerDataAsync,
                     FunctionType.GetBankManagerUserMapDataAsync,
                     FunctionType.GetBankManagerBankAccountsDataAsync,
                     FunctionType.IsBanksystemAdminAsync,
                     FunctionType.IsSlaveServerTrustedAsync,
                     FunctionType.GetAllowedItemsAsync,
                     FunctionType.GetBlacklistedItemsAsync,
                     FunctionType.GetItemInfoDataAsync,
                     FunctionType.UserExistsAsync,
                     FunctionType.OnPlayerJoinAsync, // BS-381: only notes where the player's chat lines go
                     FunctionType.OnPlayerLeaveAsync,
                     FunctionType.OnPastPlayerJoinAsync, // ignored for an untrusted slave
                     FunctionType.GetUserByUUIDAsync,
                     FunctionType.GetUserByNameAsync,
                     FunctionType.BankAccountExistsAsync,
                     FunctionType.IsAccountFrozenAsync,
                     FunctionType.BankAccountHasBankAsync,
                     FunctionType.GetBankAccountDataAsync,
                     FunctionType.GetPersonalBankAccountNrAsync_1,
                     FunctionType.GetPersonalBankAccountNrAsync_2,
                     FunctionType.GetBankAccountNumbersAsync_1,
                     FunctionType.GetBankAccountNumbersAsync_2,
                     FunctionType.GetBankAccountsDataAsync_1,
                     FunctionType.GetBankAccountsDataAsync_2,
                     FunctionType.GetPersonalBankAccountDataAsync_1,
                     FunctionType.GetPersonalBankAccountDataAsync_2,
                     FunctionType.UserHasPersonalBankAccountAsync,
                     //FunctionType.DeleteBankAccountAsync,
                     FunctionType.PersonalBankExistsAsync_1,
                     FunctionType.PersonalBankExistsAsync_2,
                     FunctionType.IsItemIDAllowedAsync,
                     //FunctionType.AllowItemIDAsync,
                     //FunctionType.DisallowItemIDAsync,
                     FunctionType.IsItemIDBlacklistedAsync,
                     FunctionType.GetItemFractionScaleFactorAsync,
                     FunctionType.GetRealMoneyCirculationAsync,
                     FunctionType.GetRealLockedMoneyCirculationAsync,
                     FunctionType.GetRealItemCirculationAsync,
                     FunctionType.GetRealLockedItemCirculationAsync,
                     FunctionType.GetCirculationDataJsonAsync,
                     FunctionType.GetCirculationDataJsonStringAsync,
                     FunctionType.ToJsonAsync,
                     FunctionType.ToJsonStringAsync -> true;

                default -> false;
            };
        }
    }

    /**
     * Makes sure that the instance exists from the beginning on and not only on the first usage
     */
    public static void setupNetworkPacket()
    {
        Request instance = Request.instance;
    }

    /**
     * Issue #79: a failed request (timeout, disconnect) or a null reply (master answered, outcome unknown) fails the
     * future instead of leaving it pending forever. Failures are logged here, which is all fire-and-forget calls get.
     */
    private CompletableFuture<OutputData> sendRequest(InputData input)
    {
        CompletableFuture<OutputData> tmpFuture;
        if(isClientSide)
            tmpFuture = Request.instance.sendRequestToServer(input);
        else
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

    private record ParamGroup_UUID_bool(UUID uuid, boolean bool)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_UUID_bool> STREAM_CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, p -> p.uuid,
                ByteBufCodecs.BOOL, p -> p.bool,
                ParamGroup_UUID_bool::new
        );
    }
    private record ParamGroup_UUID_String(UUID uuid, String string)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_UUID_String> STREAM_CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, p -> p.uuid,
                ByteBufCodecs.STRING_UTF8, p -> p.string,
                ParamGroup_UUID_String::new
        );
    }
    private record ParamGroup_int_ItemID(int integer, ItemID itemID)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_int_ItemID> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.INT, p -> p.integer,
                ItemID.STREAM_CODEC, p -> p.itemID,
                ParamGroup_int_ItemID::new
        );
    }
    private record ParamGroup_UUID_ItemID(UUID uuid, ItemID itemID)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_UUID_ItemID> STREAM_CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, p -> p.uuid,
                ItemID.STREAM_CODEC, p -> p.itemID,
                ParamGroup_UUID_ItemID::new
        );
    }
    private record ParamGroup_String_ItemID(String string, ItemID itemID)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_String_ItemID> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, p -> p.string,
                ItemID.STREAM_CODEC, p -> p.itemID,
                ParamGroup_String_ItemID::new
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
    public CompletableFuture<BankManagerData> getBankManagerDataAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(new BankManagerData(new BankManagerData.UserMapData(Map.of()), new BankManagerData.BankAccountsData(Map.of()), List.of(), List.of()));
        CompletableFuture<BankManagerData> future = new CompletableFuture<>();
        InputData inputData = new InputData(FunctionType.GetBankManagerDataAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<BankManagerData.UserMapData> getBankManagerUserMapDataAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(new BankManagerData.UserMapData(Map.of()));
        CompletableFuture<BankManagerData.UserMapData> future = new CompletableFuture<>();
        InputData inputData = new InputData(FunctionType.GetBankManagerUserMapDataAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<BankManagerData.BankAccountsData> getBankManagerBankAccountsDataAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(new BankManagerData.BankAccountsData(Map.of()));
        CompletableFuture<BankManagerData.BankAccountsData> future = new CompletableFuture<>();
        InputData inputData = new InputData(FunctionType.GetBankManagerBankAccountsDataAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> setBanksystemAdminModeAsync(UUID playerUUID, boolean isAdmin) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.SetBanksystemAdminModeAsync, new ParamGroup_UUID_bool(playerUUID, isAdmin));
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> isBanksystemAdminAsync(UUID playerUUID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.IsBanksystemAdminAsync, playerUUID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }


    @Override
    public CompletableFuture<Boolean> isSlaveServerTrustedAsync(String slaveID)
    {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.IsSlaveServerTrustedAsync, slaveID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<List<ItemID>> getAllowedItemsAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(List.of());
        CompletableFuture<List<ItemID>> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetAllowedItemsAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<List<ItemID>> getBlacklistedItemsAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(List.of());
        CompletableFuture<List<ItemID>> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetBlacklistedItemsAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<ItemInfoData> getItemInfoDataAsync(@NotNull ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(new ItemInfoData(itemID, 0,0, List.of()));
        CompletableFuture<ItemInfoData> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetItemInfoDataAsync, itemID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public void addUserAsync(@NotNull ServerPlayer player) {
        addUserAsync(player.getUUID(), player.getName().getString());
    }

    @Override
    public void addUserAsync(@NotNull UUID playerUUID, @NotNull String playerName) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return;
        InputData inputData = InputData.of(FunctionType.AddUserAsync_1, new ParamGroup_UUID_String(playerUUID, playerName));
        sendRequest(inputData);
    }

    @Override
    public void addUserAsync(@NotNull User user) {
        addUserAsync(user.getUUID(), user.getName());
    }

    @Override
    public CompletableFuture<Boolean> removeUserAsync(UUID userUUID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.RemoveUserAsync, userUUID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> userExistsAsync(UUID userUUID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.UserExistsAsync, userUUID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<@Nullable User> getUserByUUIDAsync(UUID userUUID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        CompletableFuture<@Nullable User> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetUserByUUIDAsync, userUUID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<@Nullable User> getUserByNameAsync(String name) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        CompletableFuture<@Nullable User> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetUserByNameAsync, name);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }





    @Override
    public CompletableFuture<Boolean> isAccountFrozenAsync(int accountNumber)
    {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(sendRequest(InputData.of(FunctionType.IsAccountFrozenAsync, accountNumber)), future);
        return future.thenApply(Boolean.TRUE::equals);
    }

    @Override
    public CompletableFuture<Boolean> bankAccountExistsAsync(int accountNumber)
    {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.BankAccountExistsAsync, accountNumber);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> bankAccountHasBankAsync(int accountNumber, ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.BankAccountHasBankAsync, new ParamGroup_int_ItemID(accountNumber, itemID));
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<@Nullable IAsyncBankAccount> getBankAccountAsync(int accountNumber) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        return bankAccountExistsAsync(accountNumber).thenApply(accountExists -> Boolean.TRUE.equals(accountExists) ? createBankAccount(accountNumber) : null);
    }

    @Override
    public CompletableFuture<@Nullable BankAccountData> getBankAccountDataAsync(int accountNumber) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        CompletableFuture<@Nullable BankAccountData> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetBankAccountDataAsync, accountNumber);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }


    @Override
    public CompletableFuture<@Nullable IAsyncBankAccount> createPersonalBankAccountAsync(UUID user) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        return createPersonalBankAccountGetAccountNrAsync(user).thenApply(accountNr -> accountNr <= 0 ? null : createBankAccount(accountNr));
    }

    @Override
    public CompletableFuture<Integer> createPersonalBankAccountGetAccountNrAsync(UUID user) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(ServerBankAccount.INVALID_ACCOUNT_NUMBER);
        CompletableFuture<Integer> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.CreatePersonalBankAccountGetAccountNrAsync_1, user);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Integer> createPersonalBankAccountGetAccountNrAsync(String userName) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(ServerBankAccount.INVALID_ACCOUNT_NUMBER);
        CompletableFuture<Integer> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.CreatePersonalBankAccountGetAccountNrAsync_2, userName);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Integer> getPersonalBankAccountNrAsync(UUID user) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(ServerBankAccount.INVALID_ACCOUNT_NUMBER);
        CompletableFuture<Integer> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetPersonalBankAccountNrAsync_1, user);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Integer> getPersonalBankAccountNrAsync(String userName) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(ServerBankAccount.INVALID_ACCOUNT_NUMBER);
        CompletableFuture<Integer> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetPersonalBankAccountNrAsync_2, userName);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<@Nullable IAsyncBankAccount> createBankAccountAsync(String accountName) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        return createBankAccountGetAccountNrAsync(accountName).thenApply(accountNr -> accountNr <= 0 ? null : createBankAccount(accountNr));
    }

    @Override
    public CompletableFuture<Integer> createBankAccountGetAccountNrAsync(String accountName) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(ServerBankAccount.INVALID_ACCOUNT_NUMBER);
        CompletableFuture<Integer> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.CreateBankAccountGetAccountNrAsync, accountName);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }



    @Override
    public CompletableFuture<List<IAsyncBankAccount>> getBankAccountsAsync(UUID userUUID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(List.of());
        return getBankAccountNumbersAsync(userUUID).thenApply((bankAccountDataList)->{
            List<IAsyncBankAccount> list = new ArrayList<>();
            for(Integer accountNr : bankAccountDataList)
                list.add(createBankAccount(accountNr));
            return list;
        });
    }




    @Override
    public CompletableFuture<@Nullable IAsyncBankAccount> getBankAccountByNameAsync(String accountName)
    {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        return getBankAccountNrByNameAsync(accountName).thenApply(accountNr -> accountNr <= 0 ? null : createBankAccount(accountNr));
    }
    @Override
    public CompletableFuture<Integer> getBankAccountNrByNameAsync(String accountName)
    {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(ServerBankAccount.INVALID_ACCOUNT_NUMBER);
        CompletableFuture<Integer> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetBankAccountNrByNameAsync, accountName);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }




    @Override
    public CompletableFuture<List<Integer>> getBankAccountNumbersAsync(UUID userUUID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(List.of());
        CompletableFuture<List<Integer>> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetBankAccountNumbersAsync_1, userUUID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<List<Integer>> getBankAccountNumbersAsync(ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(List.of());
        CompletableFuture<List<Integer>> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetBankAccountNumbersAsync_2, itemID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<List<BankAccountData>> getBankAccountsDataAsync(UUID userUUID)
    {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(List.of());
        CompletableFuture<List<BankAccountData>> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetBankAccountsDataAsync_1, userUUID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }


    @Override
    public CompletableFuture<List<IAsyncBankAccount>> getBankAccountsAsync(ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(List.of());
        return getBankAccountNumbersAsync(itemID).thenApply((bankAccountDataList)->{
            List<IAsyncBankAccount> list = new ArrayList<>();
            for(Integer accountNr : bankAccountDataList)
                list.add(createBankAccount(accountNr));
            return list;
        });
    }
    @Override
    public CompletableFuture<List<BankAccountData>> getBankAccountsDataAsync(ItemID itemID)
    {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(List.of());
        CompletableFuture<List<BankAccountData>> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetBankAccountsDataAsync_2, itemID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<@Nullable IAsyncBankAccount> getPersonalBankAccountAsync(UUID userUUID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        return getPersonalBankAccountNrAsync(userUUID).thenApply(accountNr -> accountNr > 0 ? createBankAccount(accountNr) : null);
    }
    @Override
    public CompletableFuture<@Nullable BankAccountData> getPersonalBankAccountDataAsync(UUID userUUID)
    {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        CompletableFuture<BankAccountData> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetPersonalBankAccountDataAsync_1, userUUID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<@Nullable IAsyncBankAccount> getPersonalBankAccountAsync(String userName) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        return getPersonalBankAccountNrAsync(userName).thenApply(accountNr -> accountNr > 0 ? createBankAccount(accountNr) : null);
    }
    @Override
    public CompletableFuture<@Nullable BankAccountData> getPersonalBankAccountDataAsync(String userName)
    {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        CompletableFuture<BankAccountData> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetPersonalBankAccountDataAsync_2, userName);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<@Nullable IAsyncBankAccount> getOrCreatePersonalBankAccountAsync(UUID userUUID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        // SM-312: a refused request (untrusted slave) answers empty -> null. Pass it on as "no account" instead of an
        // unboxing NPE, which callers reported as "request failed or timed out" after the master's refusal line.
        return createPersonalBankAccountGetAccountNrAsync(userUUID).thenApply(account -> account == null ? null : createBankAccount(account));
    }

    @Override
    public CompletableFuture<@Nullable IAsyncBankAccount> getOrCreatePersonalBankAccountAsync(@NotNull String userName) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        return createPersonalBankAccountGetAccountNrAsync(userName).thenApply(account -> account == null ? null : createBankAccount(account));
    }

    @Override
    public CompletableFuture<Boolean> userHasPersonalBankAccountAsync(UUID userUUID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.UserHasPersonalBankAccountAsync, userUUID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> deleteBankAccountAsync(int accountNumber) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.DeleteBankAccountAsync, accountNumber);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> personalBankExistsAsync(UUID owner, ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.PersonalBankExistsAsync_1, new ParamGroup_UUID_ItemID(owner, itemID));
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> personalBankExistsAsync(String ownerName, ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.PersonalBankExistsAsync_2, new ParamGroup_String_ItemID(ownerName, itemID));
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<@Nullable IAsyncBank> getPersonalBankAsync(UUID owner, ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        return getPersonalBankAccountNrAsync(owner).thenCompose(accountNr -> accountNr > 0
                ? bankAccountHasBankAsync(accountNr, itemID).<IAsyncBank>thenApply(hasBank -> Boolean.TRUE.equals(hasBank) ? createBank(accountNr, itemID) : null)
                : CompletableFuture.<IAsyncBank>completedFuture(null));
    }

    @Override
    public CompletableFuture<@Nullable IAsyncBank> getPersonalBankAsync(String ownerName, ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        return getPersonalBankAccountNrAsync(ownerName).thenCompose(accountNr -> accountNr > 0
                ? bankAccountHasBankAsync(accountNr, itemID).<IAsyncBank>thenApply(hasBank -> Boolean.TRUE.equals(hasBank) ? createBank(accountNr, itemID) : null)
                : CompletableFuture.<IAsyncBank>completedFuture(null));
    }

    @Override
    public CompletableFuture<@Nullable IAsyncBank> getOrCreatePersonalBankAsync(UUID owner, ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        CompletableFuture<Integer> accountNrFuture = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetOrCreatePersonalBankAsync_1, new ParamGroup_UUID_ItemID(owner, itemID));
        AsyncFunctionOutputData.relay(sendRequest(inputData), accountNrFuture);
        return accountNrFuture.thenApply(accountNr -> accountNr > 0 ? createBank(accountNr, itemID) : null);
    }

    @Override
    public CompletableFuture<@Nullable IAsyncBank> getOrCreatePersonalBankAsync(String ownerName, ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(null);
        CompletableFuture<Integer> accountNrFuture = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetOrCreatePersonalBankAsync_2, new ParamGroup_String_ItemID(ownerName, itemID));
        AsyncFunctionOutputData.relay(sendRequest(inputData), accountNrFuture);
        return accountNrFuture.thenApply(accountNr -> accountNr > 0 ? createBank(accountNr, itemID) : null);
    }

    @Override
    public CompletableFuture<Boolean> isItemIDAllowedAsync(ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.IsItemIDAllowedAsync, itemID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> allowItemIDAsync(ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.AllowItemIDAsync, itemID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> disallowItemIDAsync(ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.DisallowItemIDAsync, itemID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Boolean> isItemIDBlacklistedAsync(ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(false);
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.IsItemIDBlacklistedAsync, itemID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }


    @Override
    public CompletableFuture<Integer> getItemFractionScaleFactorAsync()
    {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR);
        CompletableFuture<Integer> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetItemFractionScaleFactorAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }


    @Override
    public CompletableFuture<Double> getRealMoneyCirculationAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(0.0);
        CompletableFuture<Double> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetRealMoneyCirculationAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Double> getRealLockedMoneyCirculationAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(0.0);
        CompletableFuture<Double> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetRealLockedMoneyCirculationAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Double> getRealItemCirculationAsync(ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(0.0);
        CompletableFuture<Double> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetRealItemCirculationAsync, itemID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<Double> getRealLockedItemCirculationAsync(ItemID itemID) {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(0.0);
        CompletableFuture<Double> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetRealLockedItemCirculationAsync, itemID);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<JsonElement> getCirculationDataJsonAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(new JsonObject());
        CompletableFuture<JsonElement> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetCirculationDataJsonAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<String> getCirculationDataJsonStringAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture("");
        CompletableFuture<String> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.GetCirculationDataJsonStringAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<JsonElement> toJsonAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture(new JsonObject());
        CompletableFuture<JsonElement> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.ToJsonAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    @Override
    public CompletableFuture<String> toJsonStringAsync() {
        if(!MultiServerUtils.canInteractWithBankSystem())
            return CompletableFuture.completedFuture("");
        CompletableFuture<String> future = new CompletableFuture<>();
        InputData inputData = InputData.of(FunctionType.ToJsonStringAsync);
        CompletableFuture<OutputData> outputDataFuture = sendRequest(inputData);
        AsyncFunctionOutputData.relay(outputDataFuture, future);
        return future;
    }

    /**
     * Queued player-join notifications that arrived before the slave→master
     * handshake completed. Drained on {@link #flushPendingJoins()} which is
     * invoked from {@code BankSystemModBackend.onSlaveConnectionAccepted}.
     * ConcurrentLinkedQueue: player-join callbacks fire on the server thread
     * but the drain runs on a netty event-loop thread.
     */
    private static final Queue<QueuedJoin> PENDING_JOINS = new ConcurrentLinkedQueue<>();

    public record QueuedJoin(UUID uuid, String name) {}

    @Override
    public void onPlayerJoinAsync(UUID playerUUID, String playerName) {
        if(!MultiServerUtils.canInteractWithBankSystem())
        {
            // Silent-drop bugfix: without this queue, a player who joins the slave
            // before the slave→master link is up would never get a default account
            // created on the master. Enqueue and replay on handshake accept.
            PENDING_JOINS.add(new QueuedJoin(playerUUID, playerName));
            info("queueing join for " + playerName + "/" + playerUUID + " — master not reachable yet");
            return;
        }
        debug("forwarding join for " + playerName);
        InputData inputData = InputData.of(FunctionType.OnPlayerJoinAsync, new ParamGroup_UUID_String(playerUUID, playerName));
        sendRequest(inputData);
    }

    /** Slave: tells the master that the player left. Not queued: after a lost connection the slave reports its players again. */
    public void onPlayerLeaveAsync(UUID playerUUID) {
        if (MultiServerUtils.canInteractWithBankSystem())
            sendRequest(InputData.of(FunctionType.OnPlayerLeaveAsync, playerUUID));
    }

    /**
     * Drain the queued player-join notifications accumulated while the slave→master
     * link was down. Returns the set of UUIDs replayed so the caller can dedupe
     * against currently-online players before iterating them.
     */
    public Set<UUID> flushPendingJoins() {
        Set<UUID> replayed = new HashSet<>();
        QueuedJoin q;
        while ((q = PENDING_JOINS.poll()) != null) {
            if (!replayed.add(q.uuid())) continue;
            debug("replaying queued join for " + q.name());
            // BS-381: a player who left again meanwhile may be on another server now
            FunctionType function = ServerPlayerUtilities.getOnlinePlayer(q.uuid()) == null
                    ? FunctionType.OnPastPlayerJoinAsync : FunctionType.OnPlayerJoinAsync;
            sendRequest(InputData.of(function, new ParamGroup_UUID_String(q.uuid(), q.name())));
        }
        return replayed;
    }



    private static void info(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[AsyncBankManager] " + msg);
    }
    private static void error(String msg)
    {
        BACKEND_INSTANCES.LOGGER.error("[AsyncBankManager] " + msg);
    }
    private static void error(String msg, Throwable e)
    {
        BACKEND_INSTANCES.LOGGER.error("[AsyncBankManager] " + msg, e);
    }
    private static void warn(String msg)
    {
        BACKEND_INSTANCES.LOGGER.warn("[AsyncBankManager] " + msg);
    }
    private static void debug(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[AsyncBankManager] " + msg);
    }

}
