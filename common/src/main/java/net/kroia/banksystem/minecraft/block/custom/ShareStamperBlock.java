package net.kroia.banksystem.minecraft.block.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.modutilities.RegistryCompat;
import net.kroia.banksystem.minecraft.component.BankSystemDataComponents;
import net.kroia.banksystem.minecraft.entity.BankSystemEntities;
import net.kroia.banksystem.minecraft.entity.custom.ShareStamperBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static dev.architectury.registry.menu.MenuRegistry.openExtendedMenu;

public class ShareStamperBlock extends Block implements EntityBlock {

    public static final String NAME = "share_stamper";
    public static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;
    /** Model animation state, set by the block entity (printing = processing flag, levels = slot fill in thirds). */
    public static final net.minecraft.world.level.block.state.properties.BooleanProperty PRINTING = net.minecraft.world.level.block.state.properties.BooleanProperty.create("printing");
    public static final net.minecraft.world.level.block.state.properties.IntegerProperty INPUT_LEVEL = net.minecraft.world.level.block.state.properties.IntegerProperty.create("input_level", 0, 3);
    public static final net.minecraft.world.level.block.state.properties.IntegerProperty OUTPUT_LEVEL = net.minecraft.world.level.block.state.properties.IntegerProperty.create("output_level", 0, 3);

    public ShareStamperBlock() {
        super(RegistryCompat.blockProperties(Properties.ofFullCopy(Blocks.IRON_BLOCK)
                .requiresCorrectToolForDrops()
                .strength(3.5f, 6.0f)
                .noOcclusion()
                .isRedstoneConductor((s, l, p) -> false), BankSystemMod.id(NAME)));
        this.registerDefaultState(this.defaultBlockState().setValue(FACING, Direction.NORTH)
                .setValue(PRINTING, false).setValue(INPUT_LEVEL, 0).setValue(OUTPUT_LEVEL, 0));
    }

    /** Outer box of the voxel model: full-width base plus the machine body, rotated by facing (model faces north). */
    private static VoxelShape shape(Direction f) {
        double x1 = 2, z1 = 4, x2 = 14, z2 = 16; // x1, z1, x2, z2 of the body (north)
        switch (f) {
            case SOUTH -> { double a = 16 - x2, b = 16 - z2, c = 16 - x1, d = 16 - z1; x1 = a; z1 = b; x2 = c; z2 = d; }
            case EAST  -> { double a = 16 - z2, b = x1, c = 16 - z1, d = x2; x1 = a; z1 = b; x2 = c; z2 = d; }
            case WEST  -> { double a = z1, b = 16 - x2, c = z2, d = 16 - x1; x1 = a; z1 = b; x2 = c; z2 = d; }
            default -> { }
        }
        return Shapes.or(Block.box(0, 0, 0, 16, 6, 16), Block.box(x1, 6, z1, x2, 16, z2));
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return shape(state.getValue(FACING));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, PRINTING, INPUT_LEVEL, OUTPUT_LEVEL);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState()
                .setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ShareStamperBlockEntity(pos, state);
    }

    // Drops are done by the block entity (preRemoveSideEffects from 1.21.5).
    //@Override // mc<=1.21.4
    //public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) { // mc<=1.21.4
        //if (!state.is(newState.getBlock()) && level.getBlockEntity(pos) instanceof ShareStamperBlockEntity be) be.dropContents(); // mc<=1.21.4
        //super.onRemove(state, level, pos, newState, isMoving); // mc<=1.21.4
    //} // mc<=1.21.4

    @Override
    protected final @NotNull InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                                              Player player, BlockHitResult hitResult) {
        if (level.isClientSide()) return InteractionResult.SUCCESS;
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof ShareStamperBlockEntity stamper)) return InteractionResult.SUCCESS;

        if (stamper.getBoundCompanyId() < 0) {
            if (player instanceof ServerPlayer sPlayer) {
                if (!stamper.tryAcquireViewer(sPlayer.getUUID())) {
                    sPlayer.sendSystemMessage(Component.translatable("gui.banksystem.share_stamper.in_use"));
                    return InteractionResult.SUCCESS;
                }
                openBindScreenFor(sPlayer, pos);
            }
            return InteractionResult.SUCCESS;
        }
        if (ShareStamperBlockEntity.isSlaveSide()) { // BS-262: the master decides, the menu opens on its answer
            if (player instanceof ServerPlayer sPlayer) stamper.openAfterGate(sPlayer);
            return InteractionResult.SUCCESS;
        }
        if (!stamper.hasManagePermission(player.getUUID())) {
            String companyName = stamper.getBoundCompanyName();
            net.kroia.modutilities.PlayerCompat.sendMessage(player, Component.translatable(
                    "gui.banksystem.share_stamper.no_permission", companyName), false);
            return InteractionResult.FAIL;
        }
        if (player instanceof ServerPlayer sPlayer) {
            if (!stamper.tryAcquireViewer(sPlayer.getUUID())) {
                sPlayer.sendSystemMessage(Component.translatable("gui.banksystem.share_stamper.in_use"));
                return InteractionResult.SUCCESS;
            }
            openExtendedMenu(sPlayer, stamper, buf -> buf.writeBlockPos(pos));
        }
        return InteractionResult.SUCCESS;
    }

    /**
     * Task #47 (v2.1.0) — Compute the set of companies the caller may bind {@code pos}
     * to (founder OR MANAGE OR banksystem admin) and dispatch the bind-screen open S2C.
     * On a slave (BS-262) the master lists the caller's MANAGE companies by name; the
     * {@link net.kroia.banksystem.banking.company.SlaveCompanyMirror} maps them to ids.
     */
    private static void openBindScreenFor(ServerPlayer player, BlockPos pos) {
        BlockEntity beRef = player.level().getBlockEntity(pos);
        ShareStamperBlockEntity stamperRef = beRef instanceof ShareStamperBlockEntity ssbe ? ssbe : null;
        net.kroia.banksystem.banking.company.CompanyManager cm =
                net.kroia.banksystem.banking.company.CompanyManager.get();
        java.util.UUID uuid = player.getUUID();
        if (cm == null) {
            if (!net.kroia.banksystem.util.MultiServerUtils.canInteractWithBankSystem(uuid)) { // tells the player
                if (stamperRef != null) stamperRef.releaseViewer(uuid);
                return;
            }
            net.kroia.banksystem.banking.company.AsyncCompanyManager.listCompanyNamesForCallerAsync(uuid,
                    net.kroia.banksystem.banking.company.AsyncCompanyManager.FILTER_MANAGE).thenAccept(names ->
                    player.level().getServer().execute(() -> {
                        List<net.kroia.banksystem.networking.entity.OpenStamperBindScreenPacket.Entry> entries = new ArrayList<>();
                        for (var e : net.kroia.banksystem.banking.company.SlaveCompanyMirror.snapshot())
                            if (names.contains(e.internalName()))
                                entries.add(new net.kroia.banksystem.networking.entity.OpenStamperBindScreenPacket.Entry(
                                        e.companyId(), e.internalName()));
                        sendBindScreen(player, pos, entries, stamperRef);
                    }));
            return;
        }
        java.util.Set<net.kroia.banksystem.banking.company.Company> managed =
                cm.listCompaniesManagedBy(uuid);
        // Union with founder set (founder implies manage but be defensive).
        java.util.Set<net.kroia.banksystem.banking.company.Company> founder =
                cm.listCompaniesFounderedBy(uuid);
        java.util.LinkedHashSet<net.kroia.banksystem.banking.company.Company> all = new java.util.LinkedHashSet<>();
        all.addAll(managed);
        all.addAll(founder);

        List<net.kroia.banksystem.networking.entity.OpenStamperBindScreenPacket.Entry> entries =
                new ArrayList<>(all.size());
        for (net.kroia.banksystem.banking.company.Company c : all) {
            entries.add(new net.kroia.banksystem.networking.entity.OpenStamperBindScreenPacket.Entry(
                    c.getCompanyId(), c.getName()));
        }
        sendBindScreen(player, pos, entries, stamperRef);
    }

    private static void sendBindScreen(ServerPlayer player, BlockPos pos,
                                       List<net.kroia.banksystem.networking.entity.OpenStamperBindScreenPacket.Entry> entries,
                                       @Nullable ShareStamperBlockEntity stamperRef) {
        if (entries.isEmpty() || player.hasDisconnected()) {
            player.sendSystemMessage(Component.translatable("gui.banksystem.stamper_bind.no_companies"));
            if (stamperRef != null) stamperRef.releaseViewer(player.getUUID());
            return;
        }
        net.kroia.banksystem.networking.entity.OpenStamperBindScreenPacket.send(player, pos, entries);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state,
                            @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level.isClientSide()) return;
        Integer bound = stack.get(BankSystemDataComponents.STAMPER_BINDING.get());
        if (bound == null || bound <= 0) return;
        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof ShareStamperBlockEntity s)) return;
        java.util.UUID placerUuid = placer instanceof Player p ? p.getUUID() : null;
        s.bind(bound, placerUuid);
    }

    @Override
    public @NotNull List<ItemStack> getDrops(BlockState state, LootParams.@NotNull Builder builder) {
        List<ItemStack> drops = super.getDrops(state, builder);
        BlockEntity be = builder.getOptionalParameter(LootContextParams.BLOCK_ENTITY);
        if (be instanceof ShareStamperBlockEntity s && s.getBoundCompanyId() > 0) {
            for (ItemStack drop : drops) {
                if (drop.is(this.asItem())) {
                    drop.set(BankSystemDataComponents.STAMPER_BINDING.get(), s.getBoundCompanyId());
                    break;
                }
            }
        }
        return drops;
    }

    /**
     * Task #47 (v2.1.0) — Bound stampers break {@code /20} for non-MANAGE callers.
     * Client-side path: {@link ShareStamperBlockEntity#hasManagePermission} returns
     * false because {@code CompanyManager.get()} is server-only, so all breakers see
     * the slowed rate on their client. Server-authoritative breaking is unchanged.
     */
    @Override
    public float getDestroyProgress(BlockState state, Player player, BlockGetter world, BlockPos pos) {
        float base = super.getDestroyProgress(state, player, world, pos);
        BlockEntity be = world.getBlockEntity(pos);
        if (be instanceof ShareStamperBlockEntity s
                && s.getBoundCompanyId() >= 0
                && !s.hasManagePermission(player.getUUID())) {
            return base / 20f;
        }
        return base;
    }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state,
                                                                  BlockEntityType<T> type) {
        return type == BankSystemEntities.SHARE_STAMPER_BLOCK_ENTITY.get()
                ? ShareStamperBlockEntity::tick : null;
    }
}
