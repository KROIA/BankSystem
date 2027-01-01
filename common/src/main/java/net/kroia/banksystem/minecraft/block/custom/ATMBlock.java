package net.kroia.banksystem.minecraft.block.custom;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.networking.ui.SyncOpenGUIPacket;
import net.kroia.modutilities.RegistryCompat;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.EnumMap;
import java.util.Map;

public class ATMBlock  extends TerminalBlock {

    /**
     * BS-258: per player, the ATM block their ATM screen was opened at on this server (gone when opened by the ATM
     * software). The converter commit and banknote withdraw write it as the ledger rows' block position.
     */
    // ponytail: one entry per player who used an ATM, never pruned; prune on logout if the player count gets huge
    private static final java.util.Map<java.util.UUID, net.kroia.banksystem.banking.ledger.TransactionLedger.LedgerPos> OPENED_AT = new java.util.concurrent.ConcurrentHashMap<>();

    /** @return the ATM block {@code player} opened their ATM screen at, or null (software, or never opened here). */
    public static @org.jetbrains.annotations.Nullable net.kroia.banksystem.banking.ledger.TransactionLedger.LedgerPos openedAt(java.util.UUID player) {
        return OPENED_AT.get(player);
    }

    /** Records ({@code pos} non-null) or clears where {@code player} opened the ATM screen. */
    public static void setOpenedAt(java.util.UUID player, @org.jetbrains.annotations.Nullable net.kroia.banksystem.banking.ledger.TransactionLedger.LedgerPos pos) {
        if (pos == null) OPENED_AT.remove(player);
        else OPENED_AT.put(player, pos);
    }

    public static final String NAME = "atm_block";

    /** x1, y1, z1, x2, y2, z2 of the model's parts, facing north: body, hood, console, plinth. */
    private static final double[][] PARTS = {{0, 0, 2, 16, 13, 16}, {0, 13, 4, 16, 16, 16}, {0, 5, 0, 16, 7, 2}, {0, 0, 0, 16, 1, 2}};
    private static final Map<Direction, VoxelShape> SHAPES = new EnumMap<>(Direction.class);
    static {
        for (Direction facing : Direction.Plane.HORIZONTAL) {
            VoxelShape shape = Shapes.empty();
            for (double[] p : PARTS)
                shape = Shapes.or(shape, switch (facing) {
                    case EAST -> Block.box(16 - p[5], p[1], p[0], 16 - p[2], p[4], p[3]);
                    case SOUTH -> Block.box(16 - p[3], p[1], 16 - p[5], 16 - p[0], p[4], 16 - p[2]);
                    case WEST -> Block.box(p[2], p[1], 16 - p[3], p[5], p[4], 16 - p[0]);
                    default -> Block.box(p[0], p[1], p[2], p[3], p[4], p[5]);
                });
            SHAPES.put(facing, shape);
        }
    }

    public ATMBlock() {
        super(RegistryCompat.blockProperties(Properties.ofFullCopy(Blocks.IRON_BLOCK).noOcclusion(), BankSystemMod.id(NAME)));
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPES.get(state.getValue(FACING));
    }

    @Override
    public void openGui(BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand, BlockHitResult hitResult) {

        if (level.isClientSide())
            return;

        // open screen
        if (player instanceof ServerPlayer sPlayer) {
            setOpenedAt(sPlayer.getUUID(), net.kroia.banksystem.banking.ledger.TransactionLedger.LedgerPos.of(level, pos)); // BS-258
            SyncOpenGUIPacket.send_openATMScreen(sPlayer);
        }
    }
}
