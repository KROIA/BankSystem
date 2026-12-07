package net.kroia.banksystem.integration.computercraft;

/**
 * Whether this build contains the CC: Tweaked integration. The build picks src/cc or src/nocc by gradle.properties
 * cc_tweaked_version: Minecraft versions without a CC: Tweaked release ship without the Bank Interface block.
 */
public final class ComputerCraftBuild {
    public static final boolean INCLUDED = false;

    private ComputerCraftBuild() {}
}
