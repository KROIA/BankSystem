package net.kroia.banksystem.testing.tests;

import net.kroia.banksystem.minecraft.block.BankSystemBlocks;
import net.kroia.banksystem.minecraft.block.custom.TerminalBlock;
import net.kroia.banksystem.screen.custom.ATMScreen;
import net.kroia.banksystem.testing.BankSystemTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.Locale;

/** BS-402: the 3D ATM block: its shape in every direction, its texture, and a click on its front. Register on the client only. */
public class AtmBlockGuiTests extends TestSuite {

    @Override
    public TestCategory getCategory() {
        return BankSystemTestCategories.GUI;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public void registerTests() {
        addTest("shape_follows_the_model_in_every_direction", this::shape);
        addTest("model_and_texture_are_loaded", this::texture);
        addTest("click_on_the_front_opens_the_atm", this::click);
    }

    private static BlockState atm(Direction facing) {
        return BankSystemBlocks.ATM_BLOCK.get().defaultBlockState().setValue(TerminalBlock.FACING, facing);
    }

    private TestResult shape() {
        StringBuilder bad = new StringBuilder();
        for (Direction facing : Direction.Plane.HORIZONTAL) {
            BlockState state = atm(facing);
            if (state.canOcclude()) bad.append("hides the faces of its neighbours; ");
            // pixels seen from the front: height, depth from the front edge, solid there?
            double[][] points = {{0.5, 1, 1}, {3, 1, 0}, {6, 1, 1}, {10, 1, 0}, {14.5, 1, 0}, {10, 3, 1}, {14.5, 3, 0}, {14.5, 5, 1}, {15.5, 15.5, 1}};
            for (double[] p : points)
                for (double across : new double[]{0.5, 8, 15.5}) {
                    double x = switch (facing) { case NORTH -> across; case SOUTH -> 16 - across; case EAST -> 16 - p[1]; default -> p[1]; };
                    double z = switch (facing) { case NORTH -> p[1]; case SOUTH -> 16 - p[1]; case EAST -> across; default -> 16 - across; };
                    for (var shape : new net.minecraft.world.phys.shapes.VoxelShape[]{
                            state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)}) {
                        boolean solid = false;
                        for (AABB box : shape.toAabbs()) solid |= box.contains(x / 16, p[0] / 16, z / 16);
                        if (solid != (p[2] == 1))
                            bad.append(facing).append(" height ").append(p[0]).append(" depth ").append(p[1]).append(solid ? " is solid; " : " is empty; ");
                    }
                }
        }
        return assertEquals("", bad.toString());
    }

    /** A missing model or texture would show the "missing" sprite. */
    private TestResult texture() {
        StringBuilder drawn = new StringBuilder();
        Gui.onClient(() -> {
            for (Direction facing : Direction.Plane.HORIZONTAL)
                drawn.append(Minecraft.getInstance().getModelManager().getBlockModelShaper().getParticleIcon(atm(facing)).contents().name()).append(' '); // mc<=1.21.11
                //drawn.append(Minecraft.getInstance().getModelManager().getBlockStateModelSet().getParticleMaterial(atm(facing)).sprite().contents().name()).append(' '); // mc>=26.1
        });
        return assertEquals("banksystem:block/atm_block ".repeat(4), drawn.toString());
    }

    private TestResult click() {
        var server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("singleplayer only: it places a block and moves the player");
        String player = Gui.onClient(() -> Minecraft.getInstance().player.getScoreboardName());
        double[] home = Gui.onClient(() -> {
            var p = Minecraft.getInstance().player;
            return new double[]{p.getX(), p.getY(), p.getZ()};
        });
        Gui.close(); // a suite before this one can leave its screen open
        BlockPos pos = BlockPos.containing(home[0], home[1] + 20, home[2]);
        StringBuilder bad = new StringBuilder();
        try {
            for (Direction facing : Direction.Plane.HORIZONTAL) {
                BlockPos feet = pos.relative(facing, 2);
                command(server, "setblock %d %d %d minecraft:stone", feet.getX(), feet.getY() - 1, feet.getZ());
                command(server, "setblock %d %d %d banksystem:atm_block[facing=%s]", pos.getX(), pos.getY(), pos.getZ(), facing.getSerializedName());
                // from two blocks in front, down onto the screen
                command(server, "tp %s %.1f %d %.1f %.0f 28", player, feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, facing.getOpposite().toYRot());
                boolean looking = Gui.waitUntil(() -> {
                    Minecraft mc = Minecraft.getInstance();
                    return mc.level.getBlockState(pos) == atm(facing)
                            && mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit && hit.getBlockPos().equals(pos);
                }, 200);
                if (!looking) {
                    bad.append(facing).append(": the player does not look at the ATM; ");
                    continue;
                }
                Gui.useItem();
                if (!Gui.waitUntil(() -> net.kroia.modutilities.gui.client.ClientCompat.screen() instanceof ATMScreen, 200)) bad.append(facing).append(": the ATM did not open; ");
                Gui.close();
                command(server, "setblock %d %d %d minecraft:air", feet.getX(), feet.getY() - 1, feet.getZ());
            }
        } finally {
            command(server, "fill %d %d %d %d %d %d minecraft:air", pos.getX() - 2, pos.getY() - 1, pos.getZ() - 2, pos.getX() + 2, pos.getY(), pos.getZ() + 2);
            command(server, "tp %s %.2f %.2f %.2f", player, home[0], home[1], home[2]);
            Gui.waitTicks(10);
        }
        return assertEquals("", bad.toString());
    }

    /** Runs a command with the server's rights, so the player needs none. */
    private static void command(net.minecraft.server.MinecraftServer server, String format, Object... args) {
        String command = String.format(Locale.ROOT, format, args);
        server.executeBlocking(() -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command));
    }
}
