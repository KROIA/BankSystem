package net.kroia.banksystem.minecraft.block.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.component.CardRef;
import net.kroia.banksystem.minecraft.entity.custom.ShopCounterBlockEntity;
import net.kroia.banksystem.minecraft.item.custom.card.StampedCardItem;
import net.kroia.modutilities.RegistryCompat;
import net.kroia.modutilities.gui.ScreenNotice;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult; // mc<=1.21.1
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * BS-330 C5: shop counter (placeholder model; C7 makes the voxel model). Using it with a stamped card in hand opens
 * the customer side, with anything else the worker/owner side; the logic is in {@link ShopCounterBlockEntity}. Anyone
 * can break it (no tool needed), it drops itself and holds no funds. Hardness and blast resistance like a chest.
 */
public class ShopCounterBlock extends Block implements EntityBlock {

    public static final String NAME = "shop_counter";
    public static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;

    public ShopCounterBlock() {
        super(RegistryCompat.blockProperties(Properties.of().strength(2.5f).sound(SoundType.METAL)
                .isRedstoneConductor((s, l, p) -> false), BankSystemMod.id(NAME)));
        this.registerDefaultState(this.defaultBlockState().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ShopCounterBlockEntity(pos, state);
    }

    /** The placer becomes the owner. */
    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (!level.isClientSide() && level.getBlockEntity(pos) instanceof ShopCounterBlockEntity be && placer instanceof ServerPlayer p)
            be.setOwner(p.getUUID(), p.getName().getString());
    }

    @Override
    protected final @NotNull ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, // mc<=1.21.1
    //protected final @NotNull InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, // mc>=1.21.2
                                                             Player player, InteractionHand hand, BlockHitResult hit) {
        CardRef ref = StampedCardItem.getCardRef(stack);
        if (ref == null)
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION; // mc<=1.21.1
            //return InteractionResult.TRY_WITH_EMPTY_HAND; // mc>=1.21.2
        if (!level.isClientSide() && player instanceof ServerPlayer sp && level.getBlockEntity(pos) instanceof ShopCounterBlockEntity be)
            notice(sp, be.openCustomer(sp.getUUID(), ref));
        return ItemInteractionResult.SUCCESS; // mc<=1.21.1
        //return InteractionResult.SUCCESS; // mc>=1.21.2
    }

    @Override
    protected final @NotNull InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                                              Player player, BlockHitResult hitResult) {
        if (!level.isClientSide() && player instanceof ServerPlayer sp && level.getBlockEntity(pos) instanceof ShopCounterBlockEntity be)
            notice(sp, be.openStaff(sp.getUUID()));
        return InteractionResult.SUCCESS;
    }

    private static void notice(ServerPlayer player, @Nullable Component refusal) {
        if (refusal != null) ScreenNotice.send(player, refusal);
    }
}
