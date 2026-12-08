package net.kroia.banksystem.integration.computercraft.settings;

/** A named number limit a block kind offers in its settings (e.g. SM's "max order size"); {@code labelKey} is a lang key. */
public record InterfaceLimit(String key, String labelKey) {}
