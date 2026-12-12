package net.kroia.banksystem.minecraft.block.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.entity.BankSystemEntities;
import net.kroia.banksystem.minecraft.entity.custom.CardStamperBlockEntity;
import net.kroia.modutilities.RegistryCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import static dev.architectury.registry.menu.MenuRegistry.openExtendedMenu;

/** BS-330 C3: card stamper block (placeholder model; C7 makes the voxel model). Opens the stamper menu. */
public class CardStamperBlock extends Block implements EntityBlock {

    public static final String NAME = "card_stamper";
    public static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;

    public CardStamperBlock() {
        super(RegistryCompat.blockProperties(Properties.ofFullCopy(Blocks.IRON_BLOCK)
                .requiresCorrectToolForDrops()
                .strength(3.5f, 6.0f)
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
        return new CardStamperBlockEntity(pos, state);
    }

    // Drops are done by the block entity (preRemoveSideEffects from 1.21.5).
    @Override // mc<=1.21.4
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) { // mc<=1.21.4
        if (!state.is(newState.getBlock()) && level.getBlockEntity(pos) instanceof CardStamperBlockEntity be) be.dropContents(); // mc<=1.21.4
        super.onRemove(state, level, pos, newState, isMoving); // mc<=1.21.4
    } // mc<=1.21.4

    @Override
    protected final @NotNull InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                                              Player player, BlockHitResult hitResult) {
        if (level.isClientSide()) return InteractionResult.SUCCESS;
        if (!(level.getBlockEntity(pos) instanceof CardStamperBlockEntity stamper) || !(player instanceof ServerPlayer sp))
            return InteractionResult.SUCCESS;
        openExtendedMenu(sp, stamper, buf -> buf.writeBlockPos(pos));
        return InteractionResult.SUCCESS;
    }
}
