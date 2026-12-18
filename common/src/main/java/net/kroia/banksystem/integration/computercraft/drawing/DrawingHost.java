package net.kroia.banksystem.integration.computercraft.drawing;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * A display block entity with the shared drawing interface. The Lua side ({@link DrawingLogic}) reaches the display
 * through this; the S2C frame packet finds it on the client by position. A multi-block screen answers with the state of
 * its controller, so there is one frame per screen.
 */
public interface DrawingHost {

    BlockEntity blockEntity();

    /** The position of the whole screen (its controller): the same for every block of one display. Drawing needs no owner. */
    BlockPos displayPos();

    /** The drawing state of the whole screen. */
    DisplayDrawing drawing();

    /** The canvas {width, height} in canvas units. */
    int[] canvasSize();

    /** Server: the frame was just rendered; store it and send it once to the players tracking the display. */
    void sendFrame(DrawFrame frame);

    /** Client: a frame arrived (or loaded); redraw the display. */
    void applyFrame(DrawFrame frame);

    /**
     * BS-338: whether an unconfigured screen shows its "Right-click to configure" placeholder (default true). The state
     * of the whole screen (its controller).
     */
    boolean isPlaceholderEnabled();

    /**
     * BS-338: switches the placeholder of the whole screen on or off. May be called off the server thread. The host
     * saves the flag with the block entity (NBT key {@code "placeholderEnabled"}, missing = true) and syncs it to clients.
     */
    void setPlaceholderEnabled(boolean enabled);
}
