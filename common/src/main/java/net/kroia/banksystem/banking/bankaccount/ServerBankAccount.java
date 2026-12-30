package net.kroia.banksystem.banking.bankaccount;

import net.kroia.banksystem.util.ServerThread;
import net.kroia.modutilities.NbtCompat;
import java.util.Objects;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bank.IAsyncBank;
import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.BankUser;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.banking.bank.ServerBank;
import net.kroia.banksystem.banking.binding.BankAccountBindings;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.banking.clientdata.BankUserData;
import net.kroia.banksystem.banking.clientdata.UserData;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.banking.payment.QueuedPayment;
import net.kroia.banksystem.banking.payment.StandingOrder;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.banking.ledger.TransactionLedger;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.modutilities.JsonUtilities;
import net.kroia.modutilities.persistence.ServerSaveable;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

public class ServerBankAccount implements ServerSaveable, IServerBankAccount {

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    public static void setBackend(BankSystemModBackend.Instances backend) {
        ServerBankAccount.BACKEND_INSTANCES = backend;
        User.setBackend(backend);
        ServerBank.setBackend(backend);
    }

    /**
     * Task #43 (v2.1.0) — founder invariant hook. {@code CompanyManager.install()} wires
     * this in with a real predicate; when {@code null} (slaves, or unit tests that don't
     * install CompanyManager) the founder branch of {@link #enforceManageInvariant}
     * degrades to the plain manage-invariant check.
     *
     * <p>Signature: {@code (accountNr, uuid) -> isFounderOfAccount}. Static because the
     * invariant helper itself is static — see the caller in {@code UpdateBankAccountRequest}.
     */
    @Nullable
    private static BiPredicate<Integer, UUID> founderChecker;

    public static void setFounderChecker(@Nullable BiPredicate<Integer, UUID> checker) {
        founderChecker = checker;
    }

    /** Test-visible read of the current founder checker. */
    @Nullable
    public static BiPredicate<Integer, UUID> getFounderChecker() {
        return founderChecker;
    }
    public static final int INVALID_ACCOUNT_NUMBER = 0;
    /** BS-228: longest account name; setAccountName cuts longer names, the client text box stops there. */
    public static final int MAX_ACCOUNT_NAME_LENGTH = 50;

    public record BankAccountSQL_Data(int bankAccountNr, String accountName, @Nullable ItemID accountIcon, @Nullable UUID personalBankOwner)
    {

    }


    private int accountNumber;
    private String accountName = ""; // Optional account name, can be empty
    private @Nullable ItemID accountIcon;
    /** Task #117 — frozen by an admin; persisted as "frozen" (missing = not frozen). */
    private boolean frozen = false;
    /** BS-329 — player payments arrive directly; false = they enter {@link #queuedPayments}. Persisted as "noAutoAccept" only when false. */
    private boolean autoAccept = true;
    /** BS-329 — payments waiting for this (receiving) account to accept them, oldest first. */
    private final List<QueuedPayment> queuedPayments = new ArrayList<>();
    /** BS-329 — recurring payments FROM this account. */
    private final List<StandingOrder> standingOrders = new ArrayList<>();
    /** BS-329 — next id for a queued payment or standing order of this account (one shared counter). */
    private long nextPaymentId = 1;
    /** BS-330 — credit cards of this account (settings + usage; physical cards only point here). */
    private final List<CardSpec> cards = new ArrayList<>();
    /** BS-330 — next card id; never reused. */
    private int nextCardId = 1;

    /**
     * The owner of the personal bank account, if this is a personal bank account.
     * If this is not a personal bank account, this will be null.
     * A personal bank account can still have multiple users, but only one personal bank owner.
     */
    private @Nullable User personalBankOwner;

    /**
     * Task #58 (v2.1.1) — the UUID of the player who CREATED this account via
     * {@code /bank create} or {@code /company create}. {@code null} for the auto-created
     * personal account and for legacy accounts loaded from pre-#58 worlds. Used only to
     * enforce the per-player account cap ({@code ServerBankManager.countAccountsCreatedBy})
     * — shared-account membership and company-employee status never set it, so they do not
     * count against the creator's quota.
     */
    private @Nullable UUID creatorUUID;
    /** Task #115 (v2.2.0) — creation time (epoch ms), NBT "createdAt"; 0 = legacy account (unknown). */
    private long createdAt = 0L;
    private final Map<UUID, BankUser> users = new HashMap<>();
    private final Map<ItemID, ServerBank> banks = new HashMap<>();
    private boolean hasChanges = false;

    private final List<Consumer<BankAccountData>> changeListeners = new ArrayList<>();

    private ServerBankAccount(int accountNumber) {
        this.accountNumber = accountNumber;
        this.createdAt = System.currentTimeMillis();
        this.accountIcon = ItemID.getOrRegisterFromItemStackServerSide_direct(Items.CHEST.getDefaultInstance());
    }
    private ServerBankAccount(int accountNumber, @Nullable User personalBankOwner, List<BankUser> users, Map<ItemID, ServerBank> banks) {
        this.accountNumber = accountNumber;
        this.createdAt = System.currentTimeMillis();
        this.personalBankOwner = personalBankOwner;
        this.accountIcon = ItemID.getOrRegisterFromItemStackServerSide_direct(Items.CHEST.getDefaultInstance());
        if( personalBankOwner != null) {
            this.accountName = personalBankOwner.getName()+"'s ServerBank Account";
        }
        this.banks.putAll(banks);
        // Task #33 (v2.0.5): every bank must know its owning account number so it can
        // consult the BankAccountBindings table. Attach every bank we just adopted.
        for (ServerBank bank : this.banks.values()) {
            bank.attachToAccount(this.accountNumber);
        }
        for (BankUser user : users) {
            this.users.put(user.getUUID(), user);
        }
    }
    private ServerBankAccount()
    {

    }

    public static @Nullable ServerBankAccount create(int accountNumber)
    {
        if (accountNumber <= 0) {
            return null; // Invalid account number
        }
        ServerBankAccount acc = new ServerBankAccount(accountNumber);
        BACKEND_INSTANCES.SERVER_EVENTS.BANK_ACCOUNT_CREATED.notifyListeners(acc); // Notify listeners that a new bank account has been created
        return acc; // Return the newly created bank account
    }
    public static @Nullable ServerBankAccount create(int accountNumber, List<BankUser> users, Map<ItemID, ServerBank> banks) {
        if (accountNumber <= 0 || users == null || banks == null) {
            return null; // Invalid account number or data
        }
        ServerBankAccount acc = new ServerBankAccount(accountNumber, null, users, banks);
        BACKEND_INSTANCES.SERVER_EVENTS.BANK_ACCOUNT_CREATED.notifyListeners(acc); // Notify listeners that a new bank account has been created
        return acc; // Return the newly created bank account
    }
    public static @Nullable ServerBankAccount createPersonal(int accountNumber, User user, long startMoneyBalance) {
        if (user == null || accountNumber <= 0) {
            return null; // Invalid user or account number
        }

        Map<ItemID, ServerBank> banks = new HashMap<>();
        // Task #57: money is a default-on item, gated like every other slot. ServerBank.create
        // returns null for a disallowed/blacklisted item, so a blacklisted money item now
        // yields a VALID account with no money bank rather than failing account creation.
        ServerBank moneyBank = ServerBank.create(MoneyItem.getItemID(), startMoneyBalance);
        if (moneyBank != null) {
            banks.put(MoneyItem.getItemID(), moneyBank); // Add money bank to the account
        }
        ServerBankAccount acc = new ServerBankAccount(accountNumber, user, new ArrayList<>(), banks);
        BACKEND_INSTANCES.SERVER_EVENTS.BANK_ACCOUNT_CREATED.notifyListeners(acc); // Notify listeners that a new bank account has been created
        return acc; // Return the newly created bank account
    }
    public static @Nullable ServerBankAccount createFromTag(CompoundTag tag) {
        ServerBankAccount account = new ServerBankAccount();
        if (!account.load(tag)) {
            return null; // Invalid data
        }
        return account;
    }



    public void update(MinecraftServer server)
    {
        if(hasChanges()) {
            if(!changeListeners.isEmpty()) {
                BankAccountData changes = getAccountData();
                for (Consumer<BankAccountData> currentListener : changeListeners) {
                    currentListener.accept(changes);
                }
            }
            clearChangeFlag();
        }
    }

    /**
     * Runs the Issue #67 (v2.0.6) external-drift watchdog against every bank in
     * this account. Called from {@code ServerBankManager.update} at 1 Hz,
     * BEFORE the per-account {@link #update(MinecraftServer)} pass — a detected
     * drift flips the bank's {@code changeFlag} so {@link #update(MinecraftServer)}'s
     * listener-notify loop fires in the same tick, and the cache update in
     * {@code pollExternalDrift} prevents a phantom re-notify on the next tick.
     * <p>
     * Unbound banks and unavailable providers short-circuit inside
     * {@link ServerBank#pollExternalDrift()} — this method incurs no per-bank
     * cost beyond a map iteration when no external provider is loaded.
     */
    public void pollAllExternalDrifts() {
        for (ServerBank bank : banks.values()) {
            bank.pollExternalDrift();
        }
    }





    @Override
    public boolean hasChanges()
    {
        if(hasChanges)
            return true;
        for(Map.Entry<ItemID, ServerBank> entry : banks.entrySet()) {
            if(entry.getValue().hasChanges()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void clearChangeFlag()
    {
        hasChanges = false;
        for(Map.Entry<ItemID, ServerBank> entry : banks.entrySet()) {
            entry.getValue().clearChangeFlag();
        }
    }

    /**
     * Snapshots this account's client-visible state for streaming to consumers (ATM screen,
     * BankTerminalScreen, block-entity displays, ...). Emits alias-resolved ItemIDs only
     * (Task #13 Fix B): the raw {@code banks} map may hold entries keyed by an aliased ID
     * under a legacy corrupt-alias state, and streaming those raw keys hides balances from
     * consumers that look them up by canonical ID (concrete symptom: ATM shows "no money"
     * while the bank terminal shows the balance). Duplicate resolutions (two source keys
     * collapsing to the same canonical) sum both free and locked balances — never drop
     * funds under a corrupt state.
     *
     * @return snapshot of account data with alias-resolved bank keys and deduplicated balances
     */
    @Override
    public BankAccountData getAccountData()
    {
        UserData personalBankOwnerData = null;
        if (this.personalBankOwner != null) {
            personalBankOwnerData = this.personalBankOwner.getUserData(); // Convert User to UserData
        }
        Map<UUID, BankUserData> users = new HashMap<>();
        Map<ItemID, BankData> bankData = new HashMap<>();

        for(Map.Entry<UUID, BankUser> entry : this.users.entrySet()) {
            UUID userUUID = entry.getKey();
            BankUser user = entry.getValue();
            users.put(userUUID, user.toBankUserData()); // Convert BankUser to BankUserData
        }

        // Task #13 Fix B: emit alias-resolved keys, summing balances if two source shorts
        // collapse to the same canonical (rare, only observable under Bug-A corrupt state).
        // The emitted BankData record itself carries the resolved (canonical) ItemID so its
        // own itemID field matches the map key.
        for(Map.Entry<ItemID, ServerBank> entry : this.banks.entrySet()) {
            ItemID canonical = ItemIDManager.resolveAlias(entry.getKey());
            ServerBank bank = entry.getValue();
            long balance = bank.getBalance();
            long lockedBalance = bank.getLockedBalance();
            BankData existing = bankData.get(canonical);
            if (existing != null) {
                // Sum both source contributions — clamp against overflow the same way
                // ServerBank#absorb does; a Long.MAX_VALUE clamp is the least surprising
                // fallback for the pathological case of two near-max source balances.
                balance = addClampedForAggregation(existing.balance(), balance);
                lockedBalance = addClampedForAggregation(existing.lockedBalance(), lockedBalance);
            }
            long ratio = net.kroia.banksystem.banking.binding.BankAccountBindings
                    .getRawUnitsPerItem(accountNumber, canonical);
            bankData.put(canonical, new BankData(canonical, balance, lockedBalance, ratio));
        }

        return new BankAccountData(accountNumber, accountName, accountIcon, personalBankOwnerData, users, bankData, frozen, autoAccept);
    }

    /**
     * Overflow-safe {@code long} addition used by {@link #getAccountData()} when summing
     * two alias-keyed balances into the same canonical entry.
     * Matches {@code ServerBank#addClamped}'s clamp-at-{@link Long#MAX_VALUE} semantics —
     * consistent with how bank absorption already handles the same theoretical overflow.
     *
     * @param a first addend (non-negative in practice)
     * @param b second addend (non-negative in practice)
     * @return {@code a + b}, or {@link Long#MAX_VALUE} if the sum would overflow
     */
    private static long addClampedForAggregation(long a, long b) {
        long sum = a + b;
        // If both are non-negative but the sum went negative → overflow.
        if (((a ^ sum) & (b ^ sum)) < 0)
            return Long.MAX_VALUE;
        return sum;
    }
    @Override
    public CompletableFuture<BankAccountData> getAccountDataAsync()
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(getAccountData());
        });
    }


    /*private BankAccountData getChangedAccountData()
    {
        UserData personalBankOwnerData = null;
        if (this.personalBankOwner != null) {
            personalBankOwnerData = this.personalBankOwner.getUserData(); // Convert User to UserData
        }
        Map<UUID, BankUserData> users = new HashMap<>();
        Map<ItemID, BankData> bankData = new HashMap<>();

        for(Map.Entry<UUID, BankUser> entry : this.users.entrySet()) {
            UUID userUUID = entry.getKey();
            BankUser user = entry.getValue();
            users.put(userUUID, user.toBankUserData()); // Convert BankUser to BankUserData
        }

        for(Map.Entry<ItemID, ServerBank> entry : this.banks.entrySet()) {
            ServerBank bank = entry.getValue();
            if(bank.hasChanges()) {
                ItemID itemID = entry.getKey();
                bankData.put(itemID, bank.getMinimalData()); // Convert ServerBank to BankData
            }
        }

        return new BankAccountData(accountNumber, accountName, accountIcon, personalBankOwnerData, users, bankData, frozen, autoAccept);
    }*/

    @Override
    public void subscribeBankChanges(Consumer<BankAccountData> callback)
    {
        if(callback == null)
            return;
        for(Consumer<BankAccountData> currentListener : changeListeners)
        {
            if(currentListener == callback)
                return; // Already subscribed
        }
        changeListeners.add(callback);
    }
    @Override
    public void unsubscribeBankChanges(Consumer<BankAccountData> callback)
    {
        changeListeners.remove(callback);
    }


    /**
     * Only contains the bank data for the given item ID.
     * @param itemID The item ID of the bank to get data for.
     * @return BankAccountData containing only the bank data for the given item ID, or null if the item ID is invalid.
     */
    @Override
    public @Nullable BankAccountData getAccountData(ItemID itemID)
    {
        if (itemID == null || !itemID.isValid()) {
            return null; // Invalid item ID
        }
        // Alias safety net: merged (aliased) ItemIDs resolve to their canonical entry,
        // so callers still holding an old ID reach the consolidated bank. O(1) map lookup.
        itemID = ItemIDManager.resolveAlias(itemID);
        UserData personalBankOwnerData = null;
        if (this.personalBankOwner != null) {
            personalBankOwnerData = this.personalBankOwner.getUserData(); // Convert User to UserData
        }
        Map<UUID, BankUserData> users = new HashMap<>();
        Map<ItemID, BankData> bankData = new HashMap<>();

        for(Map.Entry<UUID, BankUser> entry : this.users.entrySet()) {
            UUID userUUID = entry.getKey();
            BankUser user = entry.getValue();
            users.put(userUUID, user.toBankUserData()); // Convert BankUser to BankUserData
        }

        ServerBank bank = this.banks.get(itemID);
        if (bank != null) {
            bankData.put(itemID, bank.getMinimalData()); // Convert ServerBank to BankData
            return new BankAccountData(accountNumber, accountName, accountIcon, personalBankOwnerData, users, bankData, frozen, autoAccept);
        }
        else {
            return null; // No bank found for the item ID
        }
    }
    @Override
    public CompletableFuture<@Nullable BankAccountData> getAccountDataAsync(ItemID itemID)
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(getAccountData(itemID));
        });
    }





    @Override
    public @Nullable BankData getBankData(ItemID itemID)
    {
        if (itemID == null || !itemID.isValid()) {
            return null; // Invalid item ID
        }
        itemID = ItemIDManager.resolveAlias(itemID); // alias safety net (see getAccountData)
        ServerBank bank = banks.get(itemID);
        if (bank != null) {
            return bank.getMinimalData(); // Get minimal data for the bank with the given item ID
        }
        return null; // No bank found for the item ID
    }
    @Override
    public CompletableFuture<@Nullable BankData> getBankDataAsync(ItemID itemID)
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(getBankData(itemID));
        });
    }





    @Override
    public List<BankData> getBankData()
    {
        return banks.values().stream()
                .map(ServerBank::getMinimalData)
                .toList(); // Get minimal data for all banks in the account
    }
    @Override
    public CompletableFuture<List<BankData>> getBankDataAsync()
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(getBankData());
        });
    }




    @Override
    public @Nullable BankUserData getUserData(UUID userUUID) {
        if (userUUID == null) {
            return null; // Invalid user UUID
        }
        BankUser user = users.get(userUUID);
        if (user != null) {
            return user.toBankUserData(); // Convert BankUser to BankUserData
        }
        return null; // No user found with the given UUID
    }
    @Override
    public CompletableFuture<@Nullable BankUserData> getUserDataAsync(UUID userUUID) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(getUserData(userUUID));
        });
    }




    @Override
    public List<BankUserData> getUserData() {
        return users.values().stream()
                .map(BankUser::toBankUserData)
                .toList(); // Get data for all users in the account
    }
    @Override
    public CompletableFuture<List<BankUserData>> getUserDataAsync() {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(getUserData());
        });
    }




    @Override
    public @Nullable UserData getPersonalBankOwnerData() {
        if (personalBankOwner != null) {
            return personalBankOwner.getUserData(); // Convert User to UserData
        }
        return null; // No personal bank owner
    }
    @Override
    public CompletableFuture<@Nullable UserData> getPersonalBankOwnerDataAsync() {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(getPersonalBankOwnerData());
        });
    }





    @Override
    public int getAccountNumber() {
        return accountNumber;
    }
    @Override
    public int getAccountNumberAsync() {
        return accountNumber;
    }




    @Override
    public void setAccountName(String accountName) {
        if (accountName == null) {
            accountName = "";
        }
        if (accountName.length() > MAX_ACCOUNT_NAME_LENGTH) // BS-228: trust boundary for every rename/create path
            accountName = accountName.substring(0, MAX_ACCOUNT_NAME_LENGTH);
        hasChanges |= !this.accountName.equals(accountName);
        this.accountName = accountName;
    }
    @Override
    public void setAccountNameAsync(String accountName) {
        setAccountName(accountName);
    }



    @Override
    public String getAccountName() {
        return accountName; // Get the name of the bank account
    }
    @Override
    public CompletableFuture<String> getAccountNameAsync() {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(accountName);
        });
    }



    /** Task #115 — creation time in epoch ms, or 0 for a legacy account saved before v2.2.0. */
    public long getCreatedAt() {
        return createdAt;
    }

    /** Task #115 — raw write (tests, data repair). */
    public void setCreatedAt(long createdAt) {
        hasChanges |= this.createdAt != createdAt;
        this.createdAt = createdAt;
    }

    /** Task #117 — see {@code ISyncServerBankManager.isAccountFrozen}. */
    public boolean isFrozen() {
        return frozen;
    }

    /** Task #117 — raw flag write; use {@code ServerBankManager.setAccountFrozen} (ledger + event). */
    public void setFrozen(boolean frozen) {
        hasChanges |= this.frozen != frozen;
        this.frozen = frozen;
    }

    /** BS-329 */
    public boolean isAutoAccept() {
        return autoAccept;
    }

    /** BS-329 — raw flag write; the permission check (MANAGE) belongs to the caller. */
    public void setAutoAccept(boolean autoAccept) {
        hasChanges |= this.autoAccept != autoAccept;
        this.autoAccept = autoAccept;
    }

    /** BS-329 — reserves the next id for a queued payment (on the receiver) or a standing order (on the sender). */
    public long allocatePaymentId() {
        hasChanges = true;
        return nextPaymentId++;
    }

    /** BS-329 — copy of the queue, oldest first. */
    public List<QueuedPayment> getQueuedPayments() {
        return new ArrayList<>(queuedPayments);
    }

    public @Nullable QueuedPayment getQueuedPayment(long id) {
        for (QueuedPayment p : queuedPayments)
            if (p.id() == id) return p;
        return null;
    }

    /** No limit or reserve handling here; see the payment service. */
    public void addQueuedPayment(QueuedPayment payment) {
        queuedPayments.add(payment);
        hasChanges = true;
    }

    /** @return the removed payment, or null if the id is unknown. */
    public @Nullable QueuedPayment removeQueuedPayment(long id) {
        for (int i = 0; i < queuedPayments.size(); i++) {
            if (queuedPayments.get(i).id() == id) {
                hasChanges = true;
                return queuedPayments.remove(i);
            }
        }
        return null;
    }

    /** BS-329 — copy of the standing orders of this account. */
    public List<StandingOrder> getStandingOrders() {
        return new ArrayList<>(standingOrders);
    }

    public @Nullable StandingOrder getStandingOrder(long id) {
        for (StandingOrder o : standingOrders)
            if (o.id() == id) return o;
        return null;
    }

    public void addStandingOrder(StandingOrder order) {
        standingOrders.add(order);
        hasChanges = true;
    }

    /** Swaps the order with the same id (use the {@code with...} methods to build it). @return false if unknown. */
    public boolean replaceStandingOrder(StandingOrder updated) {
        for (int i = 0; i < standingOrders.size(); i++) {
            if (standingOrders.get(i).id() == updated.id()) {
                standingOrders.set(i, updated);
                hasChanges = true;
                return true;
            }
        }
        return false;
    }

    /** @return the removed order, or null if the id is unknown. */
    public @Nullable StandingOrder removeStandingOrder(long id) {
        for (int i = 0; i < standingOrders.size(); i++) {
            if (standingOrders.get(i).id() == id) {
                hasChanges = true;
                return standingOrders.remove(i);
            }
        }
        return null;
    }

    /** BS-330 — reserves the next card id of this account. */
    public int allocateCardId() {
        hasChanges = true;
        return nextCardId++;
    }

    /** BS-330 — copy of the card list. */
    public List<CardSpec> getCards() {
        return new ArrayList<>(cards);
    }

    public @Nullable CardSpec getCard(int cardId) {
        for (CardSpec c : cards)
            if (c.cardId() == cardId) return c;
        return null;
    }

    /** No rights check here; the card service (MANAGE) does that. */
    public void addCard(CardSpec card) {
        cards.add(card);
        hasChanges = true;
    }

    /** Swaps the card with the same id (use the {@code with...} methods). @return false if unknown. */
    public boolean replaceCard(CardSpec updated) {
        for (int i = 0; i < cards.size(); i++) {
            if (cards.get(i).cardId() == updated.cardId()) {
                cards.set(i, updated);
                hasChanges = true;
                return true;
            }
        }
        return false;
    }

    /** Deleting kills every physical copy. @return the removed card, or null if the id is unknown. */
    public @Nullable CardSpec removeCard(int cardId) {
        for (int i = 0; i < cards.size(); i++) {
            if (cards.get(i).cardId() == cardId) {
                hasChanges = true;
                return cards.remove(i);
            }
        }
        return null;
    }

    @Override
    public void setAccountIcon(@Nullable ItemID accountIcon) {
        if (accountIcon != null) {
            accountIcon = ItemIDManager.resolveAlias(accountIcon);
            if (!accountIcon.isValid()) return; // an icon never creates an item number: unknown ids keep the old icon
        }
        hasChanges |= !java.util.Objects.equals(this.accountIcon, accountIcon);
        this.accountIcon = accountIcon;
    }
    @Override
    public void setAccountIconAsync(@Nullable ItemID accountIcon) {
        setAccountIcon(accountIcon);
    }




    @Override
    public @Nullable ItemID getAccountIcon() {
        return accountIcon; // Get the icon of the bank account
    }
    @Override
    public CompletableFuture<@Nullable ItemID> getAccountIconAsync() {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(accountIcon); // Get the icon of the bank account
        });
    }







    @Override
    public int getPermission(UUID userUUID) {
        BankUser user = users.get(userUUID);
        if (user != null) {
            return user.getPermission();
        }
        if(personalBankOwner != null && personalBankOwner.getUUID().equals(userUUID)) {
            return BankPermission.getSelfOwnerPermissions(); // Return owner permissions if the user is the personalBankOwnerData
        }
        return 0; // Default to no permission if user not found
    }
    @Override
    public CompletableFuture<Integer> getPermissionAsync(UUID userUUID) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(getPermission(userUUID));
        });
    }





    @Override
    public boolean hasPermission(UUID userUUID, int permission)
    {
        if (userUUID == null || permission < 0) {
            return false; // Invalid user UUID or permission
        }
        BankUser user = users.get(userUUID);
        if (user != null) {
            return BankPermission.hasPermission(user.getPermission(), permission); // Check user's permissions
        }
        return personalBankOwner != null && personalBankOwner.getUUID().equals(userUUID); // Personal bank owner has all permissions
    }
    @Override
    public CompletableFuture<Boolean> hasPermissionAsync(UUID userUUID, int permission)
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(hasPermission(userUUID, permission));
        });
    }




    @Override
    public void setPermission(UUID userUUID, int permission)
    {
        if (userUUID == null || permission < 0) {
            return;
        }
        BankUser user = users.get(userUUID);
        if (user == null) {
            return;
        }
        user.setPermission(permission); // Update existing user's permission
        hasChanges = true;
    }
    @Override
    public void setPermissionAsync(UUID userUUID, int permission)
    {
        setPermission(userUUID, permission);
    }




    @Override
    public void addUser(User user, int permission)
    {
        if (user == null || permission < 0) {
            return;
        }
        if(personalBankOwner != null && personalBankOwner.getUUID().equals(user.getUUID())) {
            return; // Do not add the personalBankOwnerData as a user again
        }
        BankUser existingUser = users.get(user.getUUID());
        if (existingUser != null) {
            existingUser.setPermission(permission);
            hasChanges = true;
            return;
        }
        users.put(user.getUUID(), new BankUser(user, permission)); // Add new user
        hasChanges = true;
    }
    @Override
    public void addUserAsync(User user, int permission)
    {
        addUser(user, permission);
    }




    @Override
    public void setUsers(Map<User, Integer> userList)
    {
        if (userList == null) {
            return; // Invalid user list
        }
        users.clear(); // Clear existing users
        for (Map.Entry<User, Integer> entry : userList.entrySet()) {
            User user = entry.getKey();
            int permission = entry.getValue();
            if (user != null && permission >= 0) {
                if(personalBankOwner != null && personalBankOwner.getUUID().equals(user.getUUID())) {
                    continue; // Do not add the personalBankOwnerData as a user again
                }
                users.put(user.getUUID(), new BankUser(user, permission)); // Add new user
                hasChanges = true;
            }
        }
        removeNonMembersFromCards();
    }
    @Override
    public void setUsersAsync(Map<User, Integer> userList)
    {
        setUsers(userList);
    }


    /**
     * Result of {@link #enforceManageInvariant(Map, boolean)}.
     */
    public enum ManageInvariantOutcome {
        /** The proposed user set already satisfies the invariant; no mutation performed. */
        OK,
        /** No user held MANAGE; one retained user was auto-granted MANAGE (map mutated). */
        PROMOTED,
        /** The proposed set is empty; applying it would orphan the account — caller must refuse. */
        REFUSED_ORPHAN,
        /**
         * Task #43 (v2.1.0) — a Company founder's MANAGE would be removed by the proposed
         * change. Caller must refuse the user-set change and preserve the previous state.
         */
        REFUSED_FOUNDER
    }

    /**
     * Enforces the "at least one MANAGE holder" invariant for a proposed complete user set
     * (full-REPLACE semantics), for NON-personal accounts only.
     * <p>
     * Personal accounts ({@code hasOwner == true}) are always {@link ManageInvariantOutcome#OK}:
     * the personal bank owner implicitly holds MANAGE and can never be removed, so no promotion
     * is needed regardless of the proposed set.
     * <p>
     * For non-personal accounts:
     * <ul>
     *   <li>If {@code proposed} is empty → {@link ManageInvariantOutcome#REFUSED_ORPHAN}
     *       (the caller must skip the user-set mutation so the account is not orphaned).</li>
     *   <li>If any entry already holds MANAGE → {@link ManageInvariantOutcome#OK}.</li>
     *   <li>Otherwise → {@link ManageInvariantOutcome#PROMOTED}: the MANAGE bit is added to the
     *       deterministically-chosen retained user's mask (the map is mutated in place). The pick
     *       is the retained user with the MOST set permission bits ({@link Integer#bitCount}),
     *       tie-broken by lowest UUID.</li>
     * </ul>
     *
     * @param proposed the complete proposed users→permission-mask map; mutated only on PROMOTED
     * @param hasOwner  true if the account has a personal bank owner
     * @return the outcome of the invariant check
     */
    public static ManageInvariantOutcome enforceManageInvariant(Map<User, Integer> proposed, boolean hasOwner) {
        if (hasOwner) {
            return ManageInvariantOutcome.OK; // Owner implicitly holds MANAGE and cannot be removed.
        }
        if (proposed == null || proposed.isEmpty()) {
            return ManageInvariantOutcome.REFUSED_ORPHAN;
        }
        for (Integer mask : proposed.values()) {
            if (mask != null && BankPermission.hasPermission(mask, BankPermission.MANAGE.getValue())) {
                return ManageInvariantOutcome.OK;
            }
        }
        // No retained user holds MANAGE — hand off to a deterministically chosen user.
        Map.Entry<User, Integer> pick = null;
        for (Map.Entry<User, Integer> entry : proposed.entrySet()) {
            if (pick == null) {
                pick = entry;
                continue;
            }
            int entryBits = Integer.bitCount(entry.getValue() == null ? 0 : entry.getValue());
            int pickBits = Integer.bitCount(pick.getValue() == null ? 0 : pick.getValue());
            if (entryBits > pickBits) {
                pick = entry;
            } else if (entryBits == pickBits
                    && entry.getKey().getUUID().compareTo(pick.getKey().getUUID()) < 0) {
                pick = entry;
            }
        }
        int promotedMask = (pick.getValue() == null ? 0 : pick.getValue()) | BankPermission.MANAGE.getValue();
        proposed.put(pick.getKey(), promotedMask); // Key already present → value update, not structural.
        return ManageInvariantOutcome.PROMOTED;
    }

    /**
     * Task #43 (v2.1.0) — founder-aware variant of {@link #enforceManageInvariant(Map, boolean)}.
     * <p>
     * Additional pre-check: if the account is bound to a Company (per the installed
     * {@link #founderChecker}) and any UUID that <b>previously</b> held MANAGE is a founder
     * but would <b>not</b> hold MANAGE in {@code proposed} (either dropped from the set or
     * present without the MANAGE bit), returns {@link ManageInvariantOutcome#REFUSED_FOUNDER}
     * without mutating {@code proposed}. Callers must then skip the user-set change.
     * <p>
     * Personal accounts and accounts with no live founder-checker fall straight through to
     * the two-arg helper (behavior unchanged for accounts not bound to a Company).
     *
     * @param proposed  the complete proposed users→permission-mask map (mutated only on PROMOTED)
     * @param previous  the CURRENT users→permission-mask map on the account (immutable snapshot;
     *                  used to identify who was MANAGE-holder-before-the-change)
     * @param hasOwner  true if the account has a personal bank owner
     * @param accountNr the bank account number (looked up in the founder registry)
     */
    public static ManageInvariantOutcome enforceManageInvariant(
            Map<User, Integer> proposed,
            Map<User, Integer> previous,
            boolean hasOwner,
            int accountNr) {
        if (!hasOwner && founderChecker != null && previous != null) {
            for (Map.Entry<User, Integer> prevEntry : previous.entrySet()) {
                User user = prevEntry.getKey();
                if (user == null) continue;
                int prevMask = prevEntry.getValue() == null ? 0 : prevEntry.getValue();
                if (!BankPermission.hasPermission(prevMask, BankPermission.MANAGE.getValue())) continue;
                if (!founderChecker.test(accountNr, user.getUUID())) continue;
                // This user is a founder AND had MANAGE before — check proposed.
                Integer proposedMask = null;
                if (proposed != null) {
                    for (Map.Entry<User, Integer> pe : proposed.entrySet()) {
                        if (pe.getKey() != null && pe.getKey().getUUID().equals(user.getUUID())) {
                            proposedMask = pe.getValue();
                            break;
                        }
                    }
                }
                boolean stillManages = proposedMask != null
                        && BankPermission.hasPermission(proposedMask, BankPermission.MANAGE.getValue());
                if (!stillManages) {
                    return ManageInvariantOutcome.REFUSED_FOUNDER;
                }
            }
        }
        return enforceManageInvariant(proposed, hasOwner);
    }




    @Override
    public void removeUser(UUID userUUID) {
        if (userUUID == null) {
            return;
        }
        // Prevent removing the personal bank owner from their own account
        if (personalBankOwner != null && personalBankOwner.getUUID().equals(userUUID)) {
            return;
        }
        hasChanges |= users.remove(userUUID) != null; // Remove user by UUID
        removeNonMembersFromCards();
    }
    /** BS-355: who leaves the account loses the card access at once; joining again does not bring it back. A card without users pays for nobody. */
    private void removeNonMembersFromCards() {
        for (CardSpec c : getCards()) {
            List<UUID> members = c.users().stream().filter(this::hasUser).toList();
            if (members.size() != c.users().size()) replaceCard(c.withUsers(members));
        }
    }
    @Override
    public void removeUserAsync(UUID userUUID) {
        removeUser(userUUID);
    }




    @Override
    public boolean hasAnyUser() {
        return (!users.isEmpty() || personalBankOwner != null); // Check if there are any users
    }
    @Override
    public CompletableFuture<Boolean> hasAnyUserAsync() {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(hasAnyUser());
        });
    }




    @Override
    public boolean hasUser(UUID userUUID) {
        return userUUID != null && (users.containsKey(userUUID) ||
                (personalBankOwner != null && personalBankOwner.getUUID().equals(userUUID))); // Check if user exists
    }
    @Override
    public CompletableFuture<Boolean> hasUserAsync(UUID userUUID) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(hasUser(userUUID));
        });
    }




    @Override
    public @Nullable UUID getCreatorUUID() {
        return creatorUUID;
    }
    @Override
    public void setCreatorUUID(@Nullable UUID creatorUUID) {
        this.creatorUUID = creatorUUID;
    }
    public @Nullable User getPersonalBankOwner() {
        return personalBankOwner; // Get the personalBankOwnerData of the bank account
    }
    @Override
    public CompletableFuture<@Nullable User> getPersonalBankOwnerAsync() {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(personalBankOwner); // Get the personalBankOwnerData of the bank account
        });
    }






    @Override
    public @Nullable ServerBank createBank(ItemID itemID, long startBalance)
    {
        if (itemID == null || !itemID.isValid()) {
            return null; // Invalid item ID
        }
        itemID = ItemIDManager.resolveAlias(itemID); // alias safety net (see getAccountData)
        if (banks.containsKey(itemID)) {
            return banks.get(itemID); // Return existing bank if it already exists
        }
        // Task #57 chokepoint: never create a slot for a blacklisted item (incl. a disallowed
        // money bank). Stops blacklist bypass via getOrCreate…-style resurrection. Callers
        // already tolerate a null return. ServerBank.create also gates on isItemIDAllowed, but
        // this explicit check makes the skip deliberate (no phantom slot).
        if (BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync().isItemIDBlacklisted(itemID)) {
            return null;
        }
        ServerBank bank = ServerBank.create(itemID, startBalance); // Create a new bank with 0 balance
        if (bank != null) {
            bank.attachToAccount(this.accountNumber); // Task #33: attach for bindings lookup
            banks.put(itemID, bank); // Add new bank to the account
            hasChanges = true;
            logRawSlot(bank, bank.getTotalBalance(), "bank created"); // BS-254
            return bank;
        }
        return null; // Failed to create bank
    }
    @Override
    public CompletableFuture<@Nullable IAsyncBank> createBankAsync(ItemID itemID, long startBalance)
    {
        return ServerThread.call(() -> CompletableFuture.completedFuture(createBank(itemID, startBalance)));
    }





    @Override
    public void removeBank(ItemID itemID) {
        if (itemID == null || !itemID.isValid()) {
            return; // Invalid item ID
        }
        itemID = ItemIDManager.resolveAlias(itemID); // alias safety net (see getAccountData)
        ServerBank closing = banks.get(itemID);
        cancelReservedPayments(closing);
        if (closing != null) logRawSlot(closing, -closing.getTotalBalance(), "bank removed"); // BS-254
        boolean removed = banks.remove(itemID) != null;
        hasChanges |= removed;
        // Task #33 (v2.0.5): cascade-drop any external-currency binding row for the
        // slot that just went away. Idempotent when no binding existed.
        if (removed) {
            BankAccountBindings bindings =
                    BankAccountBindings.get();
            if (bindings != null) {
                net.kroia.banksystem.banking.bankmanager.ServerBankManager.auditSuspendedDrop(this, itemID, "bank removed"); // Task #148
                bindings.unbind(this.accountNumber, itemID);
            }
        }
    }
    /** BS-371: a bank that goes away takes its waiting payments along, else a later reserve would pay for them. */
    private void cancelReservedPayments(@Nullable ServerBank closing) {
        if (closing != null && closing.getLockedBalance() > 0)
            net.kroia.banksystem.banking.payment.PaymentService.cancelOutgoing(accountNumber, closing.getItemID());
    }
    /**
     * BS-254: RAW_CHANGE row for a slot created with a start balance or removed with a balance, unless the caller
     * logs it itself. A suspended binding's removal is logged by {@code ServerBankManager.auditSuspendedDrop}.
     */
    private void logRawSlot(ServerBank bank, long delta, String note) {
        if (delta == 0 || !TransactionLedger.rawLogDue(accountNumber)
                || BankAccountBindings.isSuspended(accountNumber, bank.getItemID())) return;
        TransactionLedger.logDelta(accountNumber, LedgerType.RAW_CHANGE, bank.getItemID(), delta,
                delta < 0 ? 0L : bank.getTotalBalance(), note);
    }

    @Override
    public void removeBankAsync(ItemID itemID) {
        removeBank(itemID);
    }



    @Override
    public List<ItemID> removeEmptyBanks()
    {
        List<ItemID> emptyBanks = new ArrayList<>();
        for (Map.Entry<ItemID, ServerBank> entry : banks.entrySet()) {
            ServerBank bank = entry.getValue();
            // Task #57: no "not-removable" special-casing anymore — an empty money slot is
            // pruned like any other empty slot. Task #146: a suspended binding reads as empty; keep it.
            if (bank.getTotalBalance() <= 0 && !BankAccountBindings.isSuspended(accountNumber, entry.getKey())) {
                emptyBanks.add(entry.getKey());
            }
        }
        // Task #33 (v2.0.5): cascade-drop bindings for every removed slot. Safe when
        // no binding exists — unbind is idempotent.
        BankAccountBindings bindings = BankAccountBindings.get();
        for (ItemID itemID : emptyBanks) {
            if (banks.remove(itemID) != null) {
                hasChanges = true;
                if (bindings != null) bindings.unbind(this.accountNumber, itemID);
            }
        }
        return emptyBanks; // Return list of removed empty banks
    }
    @Override
    public CompletableFuture<List<ItemID>> removeEmptyBanksAsync()
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(removeEmptyBanks());
        });
    }



    @Override
    public void removeAllBanks() {
        hasChanges |= !banks.isEmpty();
        banks.values().forEach(this::cancelReservedPayments);
        for (ServerBank bank : banks.values()) logRawSlot(bank, -bank.getTotalBalance(), "bank removed"); // BS-254
        // Task #33 (v2.0.5): every slot the account owned is going away — cascade-drop
        // the whole account's bindings in one pass.
        BankAccountBindings bindings = BankAccountBindings.get();
        if (bindings != null) {
            net.kroia.banksystem.banking.bankmanager.ServerBankManager.auditSuspendedDrop(this, null, "all banks removed"); // Task #148
            bindings.removeAllForAccount(this.accountNumber);
        }
        banks.clear(); // Clear all banks in the account
    }
    @Override
    public void removeAllBanksAsync() {
        removeAllBanks();
    }



    @Override
    public boolean hasAnyBank() {
        return !banks.isEmpty(); // Check if there are any banks
    }
    @Override
    public CompletableFuture<Boolean> hasAnyBankAsync() {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(hasAnyBank());
        });
    }




    @Override
    public boolean hasBank(ItemID itemID) {
        // Alias safety net: merged IDs resolve to their canonical bank (see getAccountData).
        return itemID != null && itemID.isValid() && banks.containsKey(ItemIDManager.resolveAlias(itemID));
    }
    @Override
    public CompletableFuture<Boolean> hasBankAsync(ItemID itemID) {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(hasBank(itemID));
        });
    }




    @Override
    public @Nullable ServerBank getBank(ItemID itemID) {
        if (itemID == null || !itemID.isValid()) {
            return null; // Invalid item ID
        }
        // Alias safety net: merged IDs resolve to their canonical bank (see getAccountData).
        return banks.get(ItemIDManager.resolveAlias(itemID)); // Get bank by item ID
    }
    @Override
    public CompletableFuture<@Nullable IAsyncBank> getBankAsync(ItemID itemID) {
        return ServerThread.call(() -> {
            if (itemID == null) {
                return CompletableFuture.completedFuture(null); // Invalid item ID
            }
            // Alias safety net: merged IDs resolve to their canonical bank (see getAccountData).
            return CompletableFuture.completedFuture(banks.get(ItemIDManager.resolveAlias(itemID))); // Get bank by item ID
        });
    }




    @Override
    public @Nullable ServerBank getOrCreateBank(ItemID itemID)
    {
        if (itemID == null || !itemID.isValid()) {
            return null; // Invalid item ID
        }
        itemID = ItemIDManager.resolveAlias(itemID); // alias safety net (see getAccountData)
        ServerBank bank = banks.get(itemID);
        if (bank == null) {
            bank = ServerBank.create(itemID, 0); // Create a new bank with 0 balance if it doesn't exist
            if (bank != null) {
                bank.attachToAccount(this.accountNumber); // Task #33: attach for bindings lookup
                banks.put(itemID, bank); // Add new bank to the account
            }
        }
        return bank; // Return the existing or newly created bank
    }
    @Override
    public CompletableFuture<@Nullable IAsyncBank> getOrCreateBankAsync(ItemID itemID)
    {
        return ServerThread.call(() -> CompletableFuture.completedFuture(getOrCreateBank(itemID)));
    }





    @Override
    public Map<ItemID, IServerBank> getAllBanks() {
        return new HashMap<>(banks); // Return a copy of all banks in the account
    }
    @Override
    public CompletableFuture<Map<ItemID, IAsyncBank>> getAllBanksAsync() {
        return ServerThread.call(() -> {
            Map<ItemID, IAsyncBank> bankMap = new HashMap<>(banks);
            return CompletableFuture.completedFuture(bankMap);
        });
    }

    @Override
    public boolean save(CompoundTag tag) {
        tag.putInt("accountNumber", accountNumber);
        tag.putString("accountName", accountName); // Save the account name
        if (frozen)
            tag.putBoolean("frozen", true); // Task #117 — absent = not frozen
        if (!autoAccept)
            tag.putBoolean("noAutoAccept", true); // BS-329 — absent = auto-accept on
        if (nextPaymentId > 1)
            tag.putLong("nextPaymentId", nextPaymentId);
        if (!queuedPayments.isEmpty()) {
            ListTag list = new ListTag();
            for (QueuedPayment p : queuedPayments) list.add(p.save());
            tag.put("queuedPayments", list);
        }
        if (!standingOrders.isEmpty()) {
            ListTag list = new ListTag();
            for (StandingOrder o : standingOrders) list.add(o.save());
            tag.put("standingOrders", list);
        }
        if (nextCardId > 1)
            tag.putInt("nextCardId", nextCardId); // BS-330
        if (!cards.isEmpty()) {
            ListTag list = new ListTag();
            for (CardSpec c : cards) list.add(c.save());
            tag.put("cards", list);
        }
        if (createdAt > 0)
            tag.putLong("createdAt", createdAt); // Task #115 — absent = legacy

        if(personalBankOwner != null)
            NbtCompat.putUUID(tag, "personalBankOwnerDataUUID", personalBankOwner.getUUID());

        if(creatorUUID != null)
            NbtCompat.putUUID(tag, "creatorUUID", creatorUUID); // Task #58 — per-player account cap

        if (accountIcon != null) {
            CompoundTag iconTag = new CompoundTag();
            accountIcon.save(iconTag); // Save the account icon if set
            tag.put("accountIcon", iconTag);
        }

        ListTag usersTag = new ListTag();
        for (BankUser user : users.values()) {
            UUID userUUID = user.getUser().getUUID();
            int permissions = user.getPermission();
            CompoundTag userTag = new CompoundTag();
            NbtCompat.putUUID(userTag, "userUUID", userUUID);
            userTag.putInt("permissions", permissions);
            usersTag.add(userTag);
        }
        tag.put("users", usersTag);

        ListTag banksTag = new ListTag();
        for (Map.Entry<ItemID, ServerBank> entry : banks.entrySet()) {
            ServerBank bank = entry.getValue();
            CompoundTag bankTag = new CompoundTag();
            bank.save(bankTag);
            banksTag.add(bankTag);
        }
        tag.put("banks", banksTag);
        return true;
    }

    /**
     * BS-383: a damaged part of the account makes the whole load fail, and that refuses the start: skipping it would
     * delete it at the next save. Only entries of an item that no longer exists (removed mod) are dropped.
     */
    private boolean damaged(String part) {
        BACKEND_INSTANCES.LOGGER.error("[ServerBankAccount] Account #" + accountNumber + " '" + accountName + "': " + part + " is damaged.");
        return false;
    }
    /** @return the entries of a saved list, null when it is damaged; empty when it is absent */
    private static @Nullable ListTag savedList(CompoundTag tag, String key) {
        if (!tag.contains(key)) return new ListTag();
        ListTag list = NbtCompat.getList(tag, key, Tag.TAG_COMPOUND);
        return tag.get(key) instanceof ListTag saved && saved.size() == list.size() ? list : null;
    }
    /** @return true when the saved item is a number or name of an item that no longer exists */
    private static boolean itemGone(CompoundTag entry, String key) {
        if (NbtCompat.contains(entry, key, Tag.TAG_STRING)) return true; // name, before ItemIDs.nbt existed
        CompoundTag item = NbtCompat.getCompound(entry, key);
        return ItemID.isNumberTag(item) && !ItemIDManager.resolveAlias(ItemID.createFromTag(item)).isValid();
    }

    @Override
    public boolean load(CompoundTag tag) {
        if (    !(tag.get("accountNumber") instanceof net.minecraft.nbt.NumericTag) ||
                !tag.contains("users") ||
                !tag.contains("banks")) {
            return false; // Invalid data
        }
        ISyncServerBankManager bankManager = BACKEND_INSTANCES.SERVER_BANK_MANAGER.getSync();
        this.accountNumber = NbtCompat.getInt(tag, "accountNumber");
        if(tag.contains("accountName")) {
            this.accountName = NbtCompat.getString(tag, "accountName");
        } else {
            this.accountName = ""; // Default to empty if not set
        }

        if(tag.contains("personalBankOwnerDataUUID")) {
            if (!NbtCompat.hasUUID(tag, "personalBankOwnerDataUUID")) return damaged("the owner");
            UUID personalBankOwnerDataUUID = NbtCompat.getUUID(tag, "personalBankOwnerDataUUID");
            this.personalBankOwner = bankManager.getUserByUUID(personalBankOwnerDataUUID);
        } else {
            this.personalBankOwner = null; // No personalBankOwnerData set
        }

        this.frozen = tag.contains("frozen") && NbtCompat.getBoolean(tag, "frozen"); // Task #117
        this.autoAccept = !(tag.contains("noAutoAccept") && NbtCompat.getBoolean(tag, "noAutoAccept")); // BS-329
        this.queuedPayments.clear();
        this.standingOrders.clear();
        long maxId = 0;
        if (tag.contains("queuedPayments")) {
            ListTag list = savedList(tag, "queuedPayments");
            if (list == null) return damaged("the payment queue");
            for (int i = 0; i < list.size(); i++) {
                QueuedPayment p = QueuedPayment.load(NbtCompat.getCompound(list, i));
                if (p != null) { queuedPayments.add(p); maxId = Math.max(maxId, p.id()); }
                else if (!itemGone(NbtCompat.getCompound(list, i), "item")) return damaged("waiting payment " + i);
            }
        }
        if (tag.contains("standingOrders")) {
            ListTag list = savedList(tag, "standingOrders");
            if (list == null) return damaged("the list of standing orders");
            for (int i = 0; i < list.size(); i++) {
                StandingOrder o = StandingOrder.load(NbtCompat.getCompound(list, i));
                if (o != null) { standingOrders.add(o); maxId = Math.max(maxId, o.id()); }
                else if (!itemGone(NbtCompat.getCompound(list, i), "item")) return damaged("standing order " + i);
            }
        }
        this.nextPaymentId = Math.max(Math.max(1, maxId + 1), tag.contains("nextPaymentId") ? NbtCompat.getLong(tag, "nextPaymentId") : 1);
        this.cards.clear();
        int maxCardId = 0;
        if (tag.contains("cards")) { // BS-330
            ListTag list = savedList(tag, "cards");
            if (list == null) return damaged("the card list");
            for (int i = 0; i < list.size(); i++) {
                CardSpec c = CardSpec.load(NbtCompat.getCompound(list, i));
                if (c == null) return damaged("card " + i);
                cards.add(c);
                maxCardId = Math.max(maxCardId, c.cardId());
            }
        }
        this.nextCardId = Math.max(Math.max(1, maxCardId + 1), tag.contains("nextCardId") ? NbtCompat.getInt(tag, "nextCardId") : 1);
        this.createdAt = tag.contains("createdAt") ? NbtCompat.getLong(tag, "createdAt") : 0L; // Task #115

        if(tag.contains("creatorUUID")) {
            this.creatorUUID = NbtCompat.getUUID(tag, "creatorUUID"); // Task #58 — per-player account cap
        } else {
            this.creatorUUID = null; // Legacy account (pre-#58) — does not count against any cap
        }

        if(tag.contains("accountIcon")) {
            CompoundTag iconTag = NbtCompat.getCompound(tag, "accountIcon");
            // Canonicalize a possibly aliased icon ID (cosmetic — it would alias-resolve
            // for rendering anyway, but persisted data should reference the canonical ID).
            this.accountIcon = ItemIDManager.resolveAlias(ItemID.createFromTag(iconTag)); // Load account icon if set
            if (!this.accountIcon.isValid()) // BS-311: icon item removed (missing mod)
                this.accountIcon = null;
        } else {
            this.accountIcon = null; // No account icon set
        }



        ListTag usersTag = savedList(tag, "users");
        if (usersTag == null) return damaged("the member list");
        for (int i = 0; i < usersTag.size(); i++) {
            CompoundTag userTag = NbtCompat.getCompound(usersTag, i);
            if (!NbtCompat.hasUUID(userTag, "userUUID")) return damaged("member " + i);
            UUID userUUID = NbtCompat.getUUID(userTag, "userUUID");
            int permissions = NbtCompat.getInt(userTag, "permissions");
            User user = bankManager.getUserByUUID(userUUID);
            if (user != null) {
                users.put(user.getUUID(), new BankUser(user, permissions));
            }
        }

        ListTag banksTag = savedList(tag, "banks");
        if (banksTag == null) return damaged("the list of balances");
        for (int i = 0; i < banksTag.size(); i++) {
            CompoundTag bankTag = NbtCompat.getCompound(banksTag, i);
            ServerBank bank = ServerBank.createFromTag(bankTag);
            if (!ServerBank.isIntact(bankTag) || (bank == null && !itemGone(bankTag, "itemID")))
                return damaged("balance " + i);
            if (bank != null) {
                // Task #33: attach for bindings lookup — must happen for both branches
                // below because absorb() drops the bank from the account, but the
                // "existing" branch's bank already got attached when it was first put.
                bank.attachToAccount(this.accountNumber);
                // ServerBank.load() canonicalizes aliased ItemIDs, so two saved banks may
                // resolve to the same key after an ItemID merge (confirmed volatile-
                // component merge, possibly from an earlier session before consolidation
                // existed). Merge their balances instead of silently dropping one — this
                // heals fragmented holdings in pre-fix worlds on the next load.
                ServerBank existing = banks.get(bank.getItemID());
                if (existing != null) {
                    existing.absorb(bank);
                } else {
                    banks.put(bank.getItemID(), bank);
                }
            }
        }
        return true;
    }

    /**
     * Consolidates this account's banks after an ItemID alias merge: every bank keyed by
     * one of the given alias IDs is merged into the bank of its canonical ID — created by
     * re-keying the alias bank in place when no canonical bank exists yet (deliberately
     * NOT via {@link ServerBank#create}, whose allowed-item check must never be able to
     * drop an existing balance). Both the free and the locked balance are preserved: the
     * sum over each merge group is identical before and after (verified, mismatches are
     * logged as errors).
     * <p>
     * Called by {@code ServerBankManager.consolidateMergedItemIDs} on the master server
     * after {@code ItemIDManager.renormalizeAndMerge()} created new aliases.
     *
     * @param aliasToCanonical alias → canonical pairs from the ItemID merge pass
     * @return the number of banks that were merged away or re-keyed
     */
    public int consolidateMergedItemIDs(Map<ItemID, ItemID> aliasToCanonical) {
        int changed = 0;
        for (Map.Entry<ItemID, ItemID> entry : aliasToCanonical.entrySet()) {
            ServerBank aliasBank = banks.remove(entry.getKey());
            if (aliasBank == null)
                continue;
            ItemID canonical = entry.getValue();
            ServerBank canonicalBank = banks.get(canonical);
            if (canonicalBank == null) {
                // No bank under the canonical ID yet: re-key the alias bank in place.
                aliasBank.rekeyForAliasMerge_internal(canonical);
                aliasBank.attachToAccount(this.accountNumber); // Task #33: idempotent re-attach
                banks.put(canonical, aliasBank);
            } else {
                // Invariant check: total over the pair must be unchanged by the merge.
                long expectedTotal = canonicalBank.getTotalBalance() + aliasBank.getTotalBalance();
                canonicalBank.absorb(aliasBank);
                if (canonicalBank.getTotalBalance() != expectedTotal) {
                    BACKEND_INSTANCES.LOGGER.error("[ServerBankAccount] Balance mismatch while consolidating "
                            + entry.getKey() + " -> " + canonical + " on account " + accountNumber
                            + " (overflow clamp): expected total " + expectedTotal
                            + ", got " + canonicalBank.getTotalBalance());
                }
            }
            changed++;
            hasChanges = true;
        }
        // Cosmetic: an aliased account icon keeps rendering through alias resolution, but
        // rewrite it so newly persisted data references the canonical ID.
        if (accountIcon != null) {
            ItemID canonicalIcon = aliasToCanonical.get(accountIcon);
            if (canonicalIcon != null) {
                accountIcon = canonicalIcon;
                hasChanges = true;
            }
        }
        return changed;
    }

    @Override
    public JsonElement toJson()
    {
        JsonObject jsonObject = new JsonObject();

        if(personalBankOwner != null)
        {
            jsonObject.add("personalBankOwner", personalBankOwner.toJson());
        }
        if(accountIcon != null) {
            jsonObject.add("accountIcon", accountIcon.toJson()); // Add account icon if set
        }

        jsonObject.addProperty("accountNumber", accountNumber);
        jsonObject.addProperty("accountName", accountName);
        JsonArray usersJson = new JsonArray();
        for (BankUser user : users.values()) {
            usersJson.add(user.toJson());
        }
        jsonObject.add("users", usersJson);

        JsonArray banksJson = new JsonArray();
        for (Map.Entry<ItemID, ServerBank> entry : banks.entrySet()) {
            banksJson.add(entry.getValue().toJson());
        }
        jsonObject.add("banks", banksJson);
        return jsonObject;
    }
    @Override
    public CompletableFuture<JsonElement> toJsonAsync()
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(toJson());
        });
    }



    @Override
    public String toJsonString()
    {
        return JsonUtilities.toPrettyString(toJson());
    }
    @Override
    public CompletableFuture<String> toJsonStringAsync()
    {
        return ServerThread.call(() -> {
            return CompletableFuture.completedFuture(toJsonString());
        });
    }

    @Override
    public String toString() {
        return toJsonString();
    }
}
