package net.kroia.banksystem.minecraft.entity.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.api.bankmanager.IAsyncBankManager;
import net.kroia.banksystem.api.bankmanager.IBankManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.card.CardSpec;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.banking.payment.PaymentService;
import net.kroia.banksystem.integration.stockmarket.StockMarketBridge;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.entity.BankSystemEntities;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.networking.BankSystemNetworking;
import net.kroia.banksystem.networking.entity.ShopCounterViewPacket;
import net.kroia.banksystem.networking.general.PaymentRequest;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MultiServerUtils;
import net.kroia.modutilities.NbtCompat;
import net.kroia.modutilities.ServerPlayerUtilities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * BS-330 C5: shop counter. Holds no funds: it only keeps the configuration and the checkout state, and charges a
 * credit card on the master ({@link PaymentService#chargeCard}; a trusted slave forwards CARD_CHARGE, an untrusted slave
 * refuses).
 * <p>
 * <b>Persisted</b> (block NBT, survives restarts): owner (+ name), workers, target account, payment item (INVALID_ID =
 * the owner has not chosen one, the default is resolved at use time), config mode, checkout {@link State}, amount, result keys.
 * <b>Transient</b>: the two sessions (one staff = worker or owner/admin in config, one customer with his card ref) and the
 * in-flight charge.
 * <p>
 * <b>Roles.</b> Owner and workers use the checkout; owner and BankSystem admins (master only) may switch config mode and
 * change the configuration, which needs config mode on. Config mode on: no customer, no payment (a customer session
 * is ended). Every action checks that the actor holds the matching session; the networking layer only checks distance
 * and passes the card the player holds.
 * <p>
 * <b>Sessions</b> end on close, logout, distance (checked lazily whenever someone touches a slot, see {@link #alive}) and
 * when the block is removed.
 * <p>
 * Amounts are fixed-point (x100). Methods returning {@code Component} return a refusal text (null = done); the caller
 * shows it as a screen notice. Async methods complete on the server thread.
 */
public class ShopCounterBlockEntity extends BlockEntity {

    public enum State { ENTRY, PENDING, RESULT }
    /** What the viewer's screen shows; CLOSED = close it. */
    public enum Screen { CLOSED, CONFIG, CHECKOUT, CUSTOMER }
    public record Worker(UUID uuid, String name) {}

    public static final long MAX_AMOUNT = 1_000_000_000_000L;
    public static final int MAX_WORKERS = 32;

    private static final String P = "gui." + BankSystemMod.MOD_ID + ".shop_counter.";
    public static final String KEY_PAID = P + "result_paid";
    public static final String KEY_DECLINED = P + "result_declined";
    public static final String KEY_FROZEN = P + "result_frozen";
    public static final String KEY_FAILED = P + "result_failed";
    public static final String KEY_TARGET = P + "result_target";
    public static final String KEY_UNTRUSTED = P + "result_untrusted";
    private static final String KEY_PAYMENT_RESULT = "message." + BankSystemMod.MOD_ID + ".payment_result_";

    private static BankSystemModBackend.Instances BACKEND_INSTANCES;
    public static void setBackend(BankSystemModBackend.Instances backend) { BACKEND_INSTANCES = backend; }

    /** Tests only: replaces the online/distance check of a session holder (fake UUIDs are offline). */
    public static volatile @Nullable Predicate<UUID> alive_forTesting;

    // ---- persisted
    private @Nullable UUID owner;
    private String ownerName = "";
    private final List<Worker> workers = new ArrayList<>();
    private int targetAccount = 0;
    private ItemID item = ItemID.INVALID_ID;
    /** The item of the open offer, frozen at sendOffer (INVALID_ID in ENTRY). */
    private ItemID offerItem = ItemID.INVALID_ID;
    private boolean configMode = true; // a new counter is configured first
    private State state = State.ENTRY;
    private long amount = 0;
    private String resultCustomer = "";
    private String resultWorker = "";

    // ---- transient
    private @Nullable UUID staff;
    private @Nullable UUID customer;
    private @Nullable CardRef customerRef;
    private boolean chargeInFlight = false;
    /** The customer who was at the screen when the sale ended: only he sees the result; reopening shows an empty screen. */
    private @Nullable UUID resultViewer;

    public ShopCounterBlockEntity(BlockPos pos, BlockState blockState) {
        super(BankSystemEntities.SHOP_COUNTER_BLOCK_ENTITY.get(), pos, blockState);
    }

    // ------------------------------------------------------------------ getters (tests)

    public @Nullable UUID getOwner() { return owner; }
    public List<Worker> getWorkers() { return List.copyOf(workers); }
    public int getTargetAccount() { return targetAccount; }
    public boolean isConfigMode() { return configMode; }
    public State getState() { return state; }
    public long getAmount() { return amount; }
    public String getResultCustomer() { return resultCustomer; }
    public String getResultWorker() { return resultWorker; }
    public @Nullable UUID getStaffSession() { return staff; }
    public @Nullable UUID getCustomerSession() { return customer; }
    /** True while the owner has not chosen a payment item. */
    public boolean isItemDefault() { return item.equals(ItemID.INVALID_ID); }

    /** Called when the block is placed. */
    public void setOwner(@Nullable UUID uuid, String name) {
        owner = uuid;
        ownerName = name == null ? "" : name;
        setChanged();
    }

    /**
     * The item customers pay with: the owner's choice, else StockMarket's trading currency, else banksystem:money.
     * Resolved on every call, never cached (a slave's currency changes once the master has answered).
     */
    public ItemID paymentItem() {
        if (!isItemDefault()) return item;
        ItemID sm = StockMarketBridge.getTradingCurrency();
        return sm.equals(ItemID.INVALID_ID) ? MoneyItem.getItemID() : sm;
    }

    /** The item of the open offer (PENDING / RESULT), else what a new offer would use. */
    public ItemID shownItem() {
        return state != State.ENTRY && !offerItem.equals(ItemID.INVALID_ID) ? offerItem : paymentItem();
    }

    public boolean isWorker(UUID u) {
        if (u.equals(owner)) return true;
        for (Worker w : workers) if (w.uuid().equals(u)) return true;
        return false;
    }

    private boolean isOwner(UUID u) { return u.equals(owner); }

    /** Tests only: replaces the game mode check of {@link #isAdmin} (fake UUIDs are offline). */
    public static volatile @Nullable Predicate<UUID> creative_forTesting;

    /**
     * BankSystem admin acting as one: master only (a slave has no sync manager), and only in creative mode. In survival
     * an admin has no more rights here than any player. Checked on every admin-only action, so a mode change takes
     * effect at once.
     */
    private static boolean isAdmin(UUID u) {
        Predicate<UUID> t = creative_forTesting;
        if (t != null ? !t.test(u) : !isCreative(u)) return false;
        IBankManager bm = BankSystemMod.getAPI().getServerBankManager();
        var sync = bm == null ? null : bm.getSync();
        return sync != null && sync.isBanksystemAdmin(u);
    }

    private static boolean isCreative(UUID u) {
        ServerPlayer p = ServerPlayerUtilities.getOnlinePlayer(u);
        return p != null && p.isCreative();
    }

    private static Component msg(String key) { return Component.translatable(P + key); }

    // ------------------------------------------------------------------ sessions

    /** Online, in this level and in reach. */
    private boolean alive(UUID u) {
        Predicate<UUID> t = alive_forTesting;
        if (t != null) return t.test(u);
        ServerPlayer p = ServerPlayerUtilities.getOnlinePlayer(u);
        return p != null && p.level() == level
                && p.distanceToSqr(worldPosition.getX() + 0.5, worldPosition.getY() + 0.5, worldPosition.getZ() + 0.5)
                <= BankSystemMod.MAX_INTERACT_DISTANCE_SQR;
    }

    private void freeDeadSessions() {
        if (staff != null && !alive(staff)) staff = null;
        if (customer != null && !alive(customer)) { customer = null; customerRef = null; resultViewer = null; }
    }

    /**
     * Owner, worker or BankSystem admin (creative only) opens the counter. The staff slot is exclusive. An admin who is
     * not a worker puts a counter that has no target account yet into config mode; a configured one opens as the
     * normal entry screen (the config switch stays available to him there).
     */
    public @Nullable Component openStaff(UUID u) {
        boolean worker = isWorker(u);
        boolean admin = !worker && isAdmin(u);
        if (!worker && !admin) return msg("not_worker");
        if (configMode && !isOwner(u) && !admin) return msg("config_busy");
        freeDeadSessions();
        if (staff != null && !staff.equals(u)) return msg("busy_staff");
        staff = u;
        if (admin && !configMode && targetAccount == 0) setConfigMode_(true);
        pushAll();
        return null;
    }

    /** A player with a stamped card in hand opens the customer side. */
    public @Nullable Component openCustomer(UUID u, @Nullable CardRef ref) {
        if (ref == null) return msg("need_card");
        if (configMode || targetAccount == 0) return msg("closed_config");
        freeDeadSessions();
        if (customer != null && !customer.equals(u)) return msg("busy_customer");
        customer = u;
        customerRef = ref;
        pushAll();
        return null;
    }

    /** The player closed the screen. */
    public void close(UUID u) {
        if (u.equals(staff)) staff = null;
        if (u.equals(customer)) { customer = null; customerRef = null; resultViewer = null; }
    }

    @Override
    public void setRemoved() {
        UUID s = staff, c = customer;
        staff = null;
        customer = null;
        customerRef = null;
        if (s != null) pushClosed(s);
        if (c != null) pushClosed(c);
        super.setRemoved();
    }

    private @Nullable Component needStaff(UUID u) {
        if (!u.equals(staff) || !alive(u)) return msg("no_session");
        return null;
    }

    // ------------------------------------------------------------------ checkout (staff)

    public @Nullable Component setAmount(UUID u, long value) {
        Component r = needStaff(u);
        if (r != null) return r;
        if (configMode) return msg("config_mode");
        if (state != State.ENTRY) return msg("bad_state");
        if (value < 0 || value > MAX_AMOUNT) return msg("bad_amount");
        amount = value;
        changed();
        return null;
    }

    /** ENTRY to PENDING: the offer is waiting for the customer. */
    public @Nullable Component sendOffer(UUID u) {
        Component r = needStaff(u);
        if (r != null) return r;
        if (configMode) return msg("config_mode");
        if (state != State.ENTRY) return msg("bad_state");
        if (targetAccount == 0) return msg("not_configured");
        if (amount <= 0) return msg("bad_amount");
        state = State.PENDING;
        offerItem = paymentItem();
        resultCustomer = "";
        resultWorker = "";
        changed();
        return null;
    }

    /** PENDING back to ENTRY, the amount stays. */
    public @Nullable Component cancelOffer(UUID u) {
        Component r = needStaff(u);
        if (r != null) return r;
        if (state != State.PENDING || chargeInFlight) return msg("bad_state");
        state = State.ENTRY;
        offerItem = ItemID.INVALID_ID;
        changed();
        return null;
    }

    /** RESULT back to ENTRY (after a payment the amount is cleared, else it stays). */
    public @Nullable Component backToEntry(UUID u) {
        Component r = needStaff(u);
        if (r != null) return r;
        if (state != State.RESULT) return msg("bad_state");
        if (KEY_PAID.equals(resultWorker)) amount = 0;
        state = State.ENTRY;
        offerItem = ItemID.INVALID_ID;
        resultCustomer = "";
        resultWorker = "";
        changed();
        return null;
    }

    // ------------------------------------------------------------------ config (owner / admin, config mode)

    /** Owner or admin switches config mode. On: the customer session ends. Off: needs a target account. */
    public @Nullable Component setConfigMode(UUID u, boolean on) {
        Component r = needStaff(u);
        if (r != null) return r;
        if (!isOwner(u) && !isAdmin(u)) return msg("not_owner");
        if (!on && targetAccount == 0) return msg("not_configured");
        setConfigMode_(on);
        changed();
        return null;
    }

    private void setConfigMode_(boolean on) {
        configMode = on;
        if (on && customer != null) {
            UUID c = customer;
            customer = null;
            customerRef = null;
            pushClosed(c);
        }
        setChanged();
    }

    private @Nullable Component needConfig(UUID u) {
        Component r = needStaff(u);
        if (r != null) return r;
        if (!isOwner(u) && !isAdmin(u)) return msg("not_owner");
        if (!configMode) return msg("config_off");
        return null;
    }

    /** Target account: the owner (not the admin acting for him) must have DEPOSIT on it; checked again at every charge. */
    public CompletableFuture<@Nullable Component> setTarget(UUID u, int account) {
        Component r = needConfig(u);
        if (r != null) return CompletableFuture.completedFuture(r);
        if (owner == null) return CompletableFuture.completedFuture(msg("no_session"));
        CompletableFuture<@Nullable Component> out = new CompletableFuture<>();
        hasDeposit(owner, account).whenComplete((ok, ex) -> onServer(() -> {
            if (ex != null || !Boolean.TRUE.equals(ok)) { out.complete(msg("no_deposit")); return; }
            targetAccount = account;
            changed();
            out.complete(null);
        }));
        return out;
    }

    /** Payment item; {@code ItemID.INVALID_ID} = back to the default. */
    public CompletableFuture<@Nullable Component> setItem(UUID u, ItemID id) {
        Component r = needConfig(u);
        if (r != null) return CompletableFuture.completedFuture(r);
        if (id == null || id.equals(ItemID.INVALID_ID)) {
            item = ItemID.INVALID_ID;
            changed();
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<@Nullable Component> out = new CompletableFuture<>();
        asyncManager().isItemIDAllowedAsync(id).whenComplete((ok, ex) -> onServer(() -> {
            if (ex != null || !Boolean.TRUE.equals(ok)) { out.complete(msg("item_not_allowed")); return; }
            item = id;
            changed();
            out.complete(null);
        }));
        return out;
    }

    public CompletableFuture<@Nullable Component> addWorker(UUID u, UUID worker) {
        Component r = needConfig(u);
        if (r != null) return CompletableFuture.completedFuture(r);
        if (isWorker(worker)) return CompletableFuture.completedFuture(null);
        if (workers.size() >= MAX_WORKERS) return CompletableFuture.completedFuture(msg("too_many_workers"));
        CompletableFuture<@Nullable Component> out = new CompletableFuture<>();
        asyncManager().getUserByUUIDAsync(worker).whenComplete((user, ex) -> onServer(() -> {
            if (ex != null || user == null) { out.complete(msg("unknown_player")); return; }
            if (!isWorker(worker) && workers.size() < MAX_WORKERS) workers.add(new Worker(worker, user.getName()));
            changed();
            out.complete(null);
        }));
        return out;
    }

    /** Adds the registered player with exactly this name (case-insensitive); unknown names are refused. */
    public CompletableFuture<@Nullable Component> addWorkerByName(UUID u, String name) {
        Component r = needConfig(u);
        if (r != null) return CompletableFuture.completedFuture(r);
        CompletableFuture<@Nullable Component> out = new CompletableFuture<>();
        asyncManager().getUserByNameAsync(name).whenComplete((user, ex) -> onServer(() -> {
            if (ex != null || user == null || !user.getName().equalsIgnoreCase(name)) { out.complete(msg("unknown_player")); return; }
            addWorker(u, user.getUUID()).whenComplete((c, ex2) -> out.complete(ex2 != null ? msg("unknown_player") : c));
        }));
        return out;
    }

    /** The owner cannot be removed. A removed worker who holds the staff session is thrown out. */
    public @Nullable Component removeWorker(UUID u, UUID worker) {
        Component r = needConfig(u);
        if (r != null) return r;
        if (isOwner(worker)) return msg("owner_stays");
        if (!workers.removeIf(w -> w.uuid().equals(worker))) return null;
        if (worker.equals(staff)) { staff = null; pushClosed(worker); }
        changed();
        return null;
    }

    // ------------------------------------------------------------------ customer

    public @Nullable Component decline(UUID u) {
        if (!u.equals(customer) || !alive(u)) return msg("no_session");
        if (state != State.PENDING || chargeInFlight) return msg("bad_state");
        finish(KEY_DECLINED, KEY_DECLINED);
        return null;
    }

    /** BS-372: like {@link #accept(UUID, CardRef)}, but only for the offer the customer saw; the worker may have sent another since. */
    public @Nullable Component accept(UUID u, @Nullable CardRef held, long seenAmount, ItemID seenItem) {
        if (state == State.PENDING && (seenAmount != amount || !shownItem().equals(seenItem))) return msg("offer_changed");
        return accept(u, held);
    }

    /**
     * The customer accepts: charges the card on the master. {@code held} is the card the player holds right now; it must
     * be the one he opened with. Config mode is checked here; the owner's DEPOSIT on the target is checked
     * again, then {@link PaymentService#chargeCard}. The outcome arrives later as the RESULT state.
     */
    public @Nullable Component accept(UUID u, @Nullable CardRef held) {
        if (!u.equals(customer) || !alive(u) || customerRef == null) return msg("no_session");
        if (state != State.PENDING || chargeInFlight) return msg("bad_state");
        if (configMode) return msg("config_mode");
        if (held == null || held.accountNr() != customerRef.accountNr() || held.cardId() != customerRef.cardId())
            return msg("need_card");
        if (targetAccount == 0 || owner == null) return msg("not_configured");
        chargeInFlight = true;
        setChanged(); // saved, see readState
        final CardRef ref = customerRef;
        final int target = targetAccount;
        final ItemID pay = shownItem();
        final long amt = amount;
        final UUID ownerId = owner;
        trusted(u).whenComplete((trusted, ex) -> onServer(() -> {
            if (ex != null || trusted == null) { finishCharge(PaymentResult.FAILED); return; }
            if (!trusted) { finish(KEY_UNTRUSTED, KEY_FAILED); return; } // untrusted slave: no card charge
            hasDeposit(ownerId, target).whenComplete((ok, ex2) -> onServer(() -> {
                if (ex2 != null || ok == null) { finishCharge(PaymentResult.FAILED); return; }
                if (!ok) { targetLost(target); return; }
                charge(u, ref, target, pay, amt).whenComplete((r, ex3) -> onServer(() ->
                        finishCharge(ex3 != null || r == null ? PaymentResult.FAILED : r)));
            }));
        }));
        return null;
    }

    /** Master: true. Slave: whether the master trusts it (null = no connection to the master). */
    private static CompletableFuture<@Nullable Boolean> trusted(UUID payer) {
        if (BACKEND_INSTANCES == null || !BACKEND_INSTANCES.isSlaveServer) return CompletableFuture.completedFuture(true);
        if (!MultiServerUtils.canInteractWithBankSystem(payer)) return CompletableFuture.completedFuture(null);
        return asyncManager().isSlaveServerTrustedAsync("").thenApply(t -> Boolean.TRUE.equals(t));
    }

    private CompletableFuture<PaymentResult> charge(UUID payer, CardRef ref, int target, ItemID pay, long amt) {
        String detail = "counter " + worldPosition.getX() + "," + worldPosition.getY() + "," + worldPosition.getZ();
        if (BACKEND_INSTANCES == null || !BACKEND_INSTANCES.isSlaveServer)
            return CompletableFuture.completedFuture(PaymentService.chargeCard(payer, ref, target, pay, amt, detail));
        return BankSystemNetworking.CARD_BLOCK_REQUEST.sendRequestToMaster(payer, new PaymentRequest.Input(
                PaymentRequest.Op.CARD_CHARGE, ref.accountNr(), target, ref.cardId(), pay, amt, 0, 0, false, detail, 0, 0))
                .thenApply(PaymentRequest.Output::result);
    }

    /** The owner lost DEPOSIT or the account is gone: both sides see the failure; a deleted account sends the counter to config mode. */
    private void targetLost(int target) {
        asyncManager().bankAccountExistsAsync(target).whenComplete((exists, ex) -> onServer(() -> {
            boolean gone = ex == null && Boolean.FALSE.equals(exists) && targetAccount == target;
            if (gone) targetAccount = 0;
            finish(KEY_TARGET, KEY_TARGET);
            if (gone) { setConfigMode_(true); pushAll(); }
        }));
    }

    private void finishCharge(PaymentResult r) {
        String customerKey = r == PaymentResult.PAID ? KEY_PAID
                : r == PaymentResult.FROZEN ? KEY_FROZEN // getPaymentResultMessage gives "" for FROZEN: own line
                : KEY_PAYMENT_RESULT + r.name().toLowerCase(java.util.Locale.ROOT);
        // privacy: the worker side learns paid / frozen / failed, never funds or limits
        finish(customerKey, r == PaymentResult.PAID || r == PaymentResult.FROZEN ? customerKey : KEY_FAILED);
    }

    private void finish(String forCustomer, String forWorker) {
        chargeInFlight = false;
        state = State.RESULT;
        resultViewer = customer;
        resultCustomer = forCustomer;
        resultWorker = forWorker;
        // soft beep for both sides: rising chime when paid, low buzz for any refusal
        if (level != null) level.playSound(null, worldPosition, (KEY_PAID.equals(forCustomer)
                        ? net.kroia.banksystem.minecraft.BankSystemSounds.SHOP_COUNTER_APPROVED
                        : net.kroia.banksystem.minecraft.BankSystemSounds.SHOP_COUNTER_DECLINED).get(),
                net.minecraft.sounds.SoundSource.BLOCKS, 0.35f, 1.0f);
        changed();
    }

    // ------------------------------------------------------------------ views

    private void changed() {
        setChanged();
        pushAll();
    }

    private void pushAll() {
        if (staff != null) push(staff);
        if (customer != null) push(customer);
    }

    private void pushClosed(UUID viewer) {
        ShopCounterViewPacket.deliver(viewer, new ShopCounterViewPacket.View(worldPosition, Screen.CLOSED, false, configMode,
                state, amount, item, isItemDefault(), targetAccount, "", List.of(), "", -1, -1, -1, ""));
    }

    private void push(UUID viewer) {
        buildView(viewer).whenComplete((v, ex) -> onServer(() -> {
            if (ex != null || v == null) {
                log("view for " + viewer + " failed: " + ex);
                return;
            }
            // the session may have ended while the data was on its way
            if (!viewer.equals(staff) && !viewer.equals(customer)) return;
            ShopCounterViewPacket.deliver(viewer, v);
        }));
    }

    /** The snapshot the viewer's screen shows; completes on any thread. */
    public CompletableFuture<ShopCounterViewPacket.View> buildView(UUID viewer) {
        final Screen screen = viewer.equals(customer) ? Screen.CUSTOMER
                : viewer.equals(staff) ? (configMode ? Screen.CONFIG : Screen.CHECKOUT) : Screen.CLOSED;
        final ItemID pay = shownItem();
        final boolean isDefault = isItemDefault();
        final boolean ownerView = isOwner(viewer);
        // privacy: a customer who was not there when the sale ended sees neither its result nor its amount; the same
        // for an amount the worker is still typing (the customer sees it once the offer is sent)
        final boolean hide = screen == Screen.CUSTOMER
                && (state == State.ENTRY || (state == State.RESULT && !viewer.equals(resultViewer)));
        final String result = hide ? "" : screen == Screen.CUSTOMER ? resultCustomer : resultWorker;
        final List<Worker> ws = new ArrayList<>();
        if (screen == Screen.CONFIG) {
            if (owner != null) ws.add(new Worker(owner, ownerName));
            ws.addAll(workers);
        }
        final State st = hide ? State.ENTRY : state;
        final long amt = hide ? 0 : amount;
        final int target = targetAccount;
        final boolean cfg = configMode;
        final CardRef ref = customerRef;
        final BlockPos pos = worldPosition;
        CompletableFuture<String> name = target == 0 ? CompletableFuture.completedFuture("")
                : asyncManager().getBankAccountAsync(target).thenCompose(a -> a == null
                        ? CompletableFuture.completedFuture("") : a.getAccountNameAsync())
                    .exceptionally(e -> "");
        boolean cust = screen == Screen.CUSTOMER && ref != null;
        CompletableFuture<CustomerInfo> info = cust ? customerInfo(viewer, ref, pay) : CompletableFuture.completedFuture(CustomerInfo.HIDDEN);
        return name.thenCombine(info, (n, c) -> new ShopCounterViewPacket.View(pos, screen, ownerView, cfg, st, amt, pay,
                isDefault, target, n, ws, result, c.balance(), c.limit(), c.used(), c.cardName()));
    }

    /** cardLimit of the view: the card pays this item without a limit (not {@code onlyListed}). */
    public static final long LIMIT_NONE = -2;

    /** What the customer sees of his card and its account for the payment item; -1 / "" = not shown. */
    private record CustomerInfo(long balance, long limit, long used, String cardName) {
        static final CustomerInfo HIDDEN = new CustomerInfo(-1, -1, -1, "");
    }

    /**
     * BS-359: only a player who may use the card sees its data: listed on it and still a member of the account. Anyone
     * else (a found or stolen card) gets {@link CustomerInfo#HIDDEN}.
     */
    private CompletableFuture<CustomerInfo> customerInfo(UUID viewer, CardRef ref, ItemID pay) {
        if (BACKEND_INSTANCES == null || !BACKEND_INSTANCES.isSlaveServer) {
            ServerBankAccount acc = localAccount(ref);
            CardSpec spec = acc == null ? null : acc.getCard(ref.cardId());
            if (spec == null || !spec.users().contains(viewer) || !acc.hasUser(viewer))
                return CompletableFuture.completedFuture(CustomerInfo.HIDDEN);
            CardSpec.ItemLimit l = spec.resetIfDue(PaymentService.now()).getLimit(pay);
            long none = spec.onlyListed() ? -1 : LIMIT_NONE;
            return balance(ref, pay).thenApply(b -> new CustomerInfo(b, l == null ? none : l.limit(), l == null ? none : l.used(), spec.name()));
        }
        return cardView(viewer, ref).thenCompose(v -> { // the master checks the membership
            if (v == null || v.users().stream().noneMatch(u -> viewer.equals(u.uuid())))
                return CompletableFuture.completedFuture(CustomerInfo.HIDDEN);
            PaymentRequest.CardLimitView l = v.limits().stream().filter(x -> x.item().equals(pay)).findFirst().orElse(null);
            long none = v.onlyListed() ? -1 : LIMIT_NONE;
            return balance(ref, pay).thenApply(b -> new CustomerInfo(b, l == null ? none : l.limit(), l == null ? none : l.used(), v.name()));
        });
    }

    /** Balance of the card's account; -1 if it can't be read. */
    private CompletableFuture<Long> balance(CardRef ref, ItemID pay) {
        return asyncManager().getBankAccountAsync(ref.accountNr()).thenCompose(a -> a == null
                ? CompletableFuture.completedFuture(-1L)
                : a.getBankAsync(pay).thenCompose(b -> b == null ? CompletableFuture.completedFuture(0L) : b.getBalanceAsync()))
                .exceptionally(e -> -1L);
    }

    /** Slave: the card as the master shows it to this player (he is listed on it); null on any failure. */
    private CompletableFuture<PaymentRequest.CardView> cardView(UUID viewer, CardRef ref) {
        try {
            return BankSystemNetworking.PAYMENT_REQUEST.sendRequestToMaster(viewer, new PaymentRequest.Input(
                    PaymentRequest.Op.CARD_INFO, ref.accountNr(), 0, ref.cardId(), ItemID.INVALID_ID, 0, 0, 0, false, "", 0, 0))
                    .thenApply(o -> o.result() == PaymentResult.OK && !o.cards().isEmpty() ? o.cards().get(0) : null)
                    .exceptionally(e -> null);
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(null);
        }
    }

    private static @Nullable ServerBankAccount localAccount(CardRef ref) {
        IBankManager bm = BankSystemMod.getAPI().getServerBankManager();
        var sync = bm == null ? null : bm.getSync();
        return sync != null && sync.getBankAccount(ref.accountNr()) instanceof ServerBankAccount acc ? acc : null;
    }

    // ------------------------------------------------------------------ helpers

    private static IAsyncBankManager asyncManager() {
        return BankSystemMod.getAPI().getServerBankManager().getAsync();
    }

    private static CompletableFuture<Boolean> hasDeposit(UUID player, int account) {
        return asyncManager().getBankAccountAsync(account).thenCompose(a -> a == null
                ? CompletableFuture.completedFuture(false) : a.hasPermissionAsync(player, BankPermission.DEPOSIT));
    }

    /** Runs on the server thread (now if already there). */
    private void onServer(Runnable r) {
        MinecraftServer srv = level != null ? level.getServer() : null;
        if (srv == null || srv.isSameThread()) r.run();
        else srv.execute(r);
    }

    private void log(String s) {
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.LOGGER != null) BACKEND_INSTANCES.LOGGER.warn("[ShopCounter " + worldPosition + "] " + s);
    }

    // ------------------------------------------------------------------ NBT

    @Override // mc<=1.21.5
    public void loadAdditional(CompoundTag tag, HolderLookup.Provider p) { super.loadAdditional(tag, p); readState(tag); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //public void loadAdditional(net.minecraft.world.level.storage.ValueInput input) { super.loadAdditional(input); readState(net.kroia.modutilities.NbtCompat.readAll(input)); } // mc>=1.21.6

    @Override // mc<=1.21.5
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider p) { super.saveAdditional(tag, p); writeState(tag); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //protected void saveAdditional(net.minecraft.world.level.storage.ValueOutput output) { super.saveAdditional(output); CompoundTag tag = new CompoundTag(); writeState(tag); net.kroia.modutilities.NbtCompat.writeAll(output, tag); } // mc>=1.21.6

    public void writeState(CompoundTag tag) {
        if (owner != null) NbtCompat.putUUID(tag, "Owner", owner);
        tag.putString("OwnerName", ownerName);
        ListTag list = new ListTag();
        for (Worker w : workers) {
            CompoundTag t = new CompoundTag();
            NbtCompat.putUUID(t, "Uuid", w.uuid());
            t.putString("Name", w.name());
            list.add(t);
        }
        tag.put("Workers", list);
        tag.putInt("Target", targetAccount);
        CompoundTag it = new CompoundTag();
        item.save(it);
        tag.put("Item", it);
        CompoundTag oi = new CompoundTag();
        offerItem.save(oi);
        tag.put("OfferItem", oi);
        tag.putBoolean("ConfigMode", configMode);
        tag.putString("State", state.name());
        tag.putBoolean("ChargeInFlight", chargeInFlight);
        tag.putLong("Amount", amount);
        tag.putString("ResultCustomer", resultCustomer);
        tag.putString("ResultWorker", resultWorker);
    }

    public void readState(CompoundTag tag) {
        owner = NbtCompat.hasUUID(tag, "Owner") ? NbtCompat.getUUID(tag, "Owner") : null;
        ownerName = NbtCompat.getString(tag, "OwnerName");
        workers.clear();
        ListTag list = NbtCompat.getList(tag, "Workers", 10);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag t = NbtCompat.getCompound(list, i);
            if (NbtCompat.hasUUID(t, "Uuid")) workers.add(new Worker(NbtCompat.getUUID(t, "Uuid"), NbtCompat.getString(t, "Name")));
        }
        targetAccount = NbtCompat.getInt(tag, "Target");
        ItemID loaded = new ItemID(ItemID.INVALID_ID);
        item = NbtCompat.contains(tag, "Item", 10) && loaded.load(NbtCompat.getCompound(tag, "Item")) ? loaded : ItemID.INVALID_ID;
        ItemID offer = new ItemID(ItemID.INVALID_ID);
        offerItem = NbtCompat.contains(tag, "OfferItem", 10) && offer.load(NbtCompat.getCompound(tag, "OfferItem")) ? offer : ItemID.INVALID_ID;
        configMode = !NbtCompat.contains(tag, "ConfigMode", 1) || NbtCompat.getBoolean(tag, "ConfigMode");
        try { state = State.valueOf(NbtCompat.getString(tag, "State")); } catch (IllegalArgumentException e) { state = State.ENTRY; }
        // BS-372: unloaded while the master was charging the card. The payment may have gone through, so the offer must not be open again.
        if (state == State.PENDING && NbtCompat.getBoolean(tag, "ChargeInFlight")) {
            state = State.ENTRY;
            offerItem = ItemID.INVALID_ID;
        }
        amount = NbtCompat.getLong(tag, "Amount");
        resultCustomer = NbtCompat.getString(tag, "ResultCustomer");
        resultWorker = NbtCompat.getString(tag, "ResultWorker");
    }
}
