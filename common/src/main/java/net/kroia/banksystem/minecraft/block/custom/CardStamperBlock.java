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
import net.minecraft.world.level.BlockGetter;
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
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import static dev.architectury.registry.menu.MenuRegistry.openExtendedMenu;

/** BS-330 C3: card stamper block (placeholder model; C7 makes the voxel model). Opens the stamper menu. */
public class CardStamperBlock extends Block implements EntityBlock {

    public static final String NAME = "card_stamper";
    public static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;
    /** A card lies in the blank or output slot: the model shows it on the tray. */
    public static final net.minecraft.world.level.block.state.properties.BooleanProperty CARD = net.minecraft.world.level.block.state.properties.BooleanProperty.create("card");

    public CardStamperBlock() {
        super(RegistryCompat.blockProperties(Properties.ofFullCopy(Blocks.IRON_BLOCK)
                .requiresCorrectToolForDrops()
                .strength(3.5f, 6.0f)
                .noOcclusion()
                .isRedstoneConductor((s, l, p) -> false), BankSystemMod.id(NAME)));
        this.registerDefaultState(this.defaultBlockState().setValue(FACING, Direction.NORTH).setValue(CARD, false));
    }


    /** Outer box of the voxel model: full-width base plus the upper part, rotated by facing (model faces north). */
    private static VoxelShape shape(Direction f) {
        double[] u = {3, 3, 13, 15}; // x1, z1, x2, z2 of the upper part (north)
        double x1 = u[0], z1 = u[1], x2 = u[2], z2 = u[3];
        switch (f) {
            case SOUTH -> { double a = 16 - x2, b = 16 - z2, c = 16 - x1, d = 16 - z1; x1 = a; z1 = b; x2 = c; z2 = d; }
            case EAST  -> { double a = 16 - z2, b = x1, c = 16 - z1, d = x2; x1 = a; z1 = b; x2 = c; z2 = d; }
            case WEST  -> { double a = z1, b = 16 - x2, c = z2, d = 16 - x1; x1 = a; z1 = b; x2 = c; z2 = d; }
            default -> { }
        }
        return Shapes.or(Block.box(0, 0, 0, 16, 5, 16), Block.box(x1, 5, z1, x2, 16, z2));
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return shape(state.getValue(FACING));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, CARD);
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
    //@Override // mc<=1.21.4
    //public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) { // mc<=1.21.4
        //if (!state.is(newState.getBlock()) && level.getBlockEntity(pos) instanceof CardStamperBlockEntity be) be.dropContents(); // mc<=1.21.4
        //super.onRemove(state, level, pos, newState, isMoving); // mc<=1.21.4
    //} // mc<=1.21.4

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
