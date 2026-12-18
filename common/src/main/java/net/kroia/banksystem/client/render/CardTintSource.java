package net.kroia.banksystem.client.render;

//import com.mojang.serialization.MapCodec; // mc>=1.21.4
//import net.kroia.banksystem.BankSystemMod; // mc>=1.21.4
//import net.kroia.banksystem.BankSystemModBackend; // mc>=1.21.4
//import net.minecraft.client.color.item.ItemTintSource; // mc>=1.21.4
//import net.minecraft.client.color.item.ItemTintSources; // mc>=1.21.4
//import net.minecraft.client.multiplayer.ClientLevel; // mc>=1.21.4
//import net.minecraft.resources.ResourceLocation; // mc>=1.21.4 mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
//import net.minecraft.util.ExtraCodecs; // mc>=1.21.4
//import net.minecraft.world.entity.LivingEntity; // mc>=1.21.4
//import net.minecraft.world.item.ItemStack; // mc>=1.21.4
//import org.jetbrains.annotations.Nullable; // mc>=1.21.4

//import java.lang.reflect.Field; // mc>=1.21.4
//import java.lang.reflect.Modifier; // mc>=1.21.4

///** // mc>=1.21.4
 //* MC 1.21.4+ only (BS-353): item tint source {@code banksystem:card_tint}, used by {@code items/stamped_card.json}. // mc>=1.21.4
 //* Replaces the item color handler of {@link CardColorHandler}; client only. // mc>=1.21.4
 //*/ // mc>=1.21.4
//public record CardTintSource() implements ItemTintSource { // mc>=1.21.4
    //public static final ResourceLocation ID = BankSystemMod.id("card_tint"); // mc>=1.21.4 mc<=1.21.10
    //public static final Identifier ID = BankSystemMod.id("card_tint"); // mc>=1.21.11
    //public static final MapCodec<CardTintSource> MAP_CODEC = MapCodec.unit(new CardTintSource()); // mc>=1.21.4

    //private static BankSystemModBackend.Instances BACKEND_INSTANCES; // mc>=1.21.4

    //public static void setBackend(BankSystemModBackend.Instances backend) { // mc>=1.21.4
        //BACKEND_INSTANCES = backend; // mc>=1.21.4
    //} // mc>=1.21.4

    //@Override // mc>=1.21.4
    //public int calculate(ItemStack stack, @Nullable ClientLevel level, @Nullable LivingEntity entity) { // mc>=1.21.4
        //return 0xFF000000 | CardColorHandler.liveTint(stack); // mc>=1.21.4
    //} // mc>=1.21.4

    //@Override // mc>=1.21.4
    //public MapCodec<CardTintSource> type() { // mc>=1.21.4
        //return MAP_CODEC; // mc>=1.21.4
    //} // mc>=1.21.4

    ///** // mc>=1.21.4
     //* Fabric has no API for tint source types in 1.21.4, so the type is added to the vanilla id mapper directly. // mc>=1.21.4
     //* The field is located by type, so it works with any mappings. Must run before the first resource reload. // mc>=1.21.4
     //* NeoForge uses RegisterColorHandlersEvent.ItemTintSources instead. // mc>=1.21.4
     //*/ // mc>=1.21.4
    //@SuppressWarnings("unchecked") // mc>=1.21.4
    //public static void registerViaVanillaMapper() { // mc>=1.21.4
        //try { // mc>=1.21.4
            //for (Field field : ItemTintSources.class.getDeclaredFields()) { // mc>=1.21.4
                //if (Modifier.isStatic(field.getModifiers()) && field.getType() == ExtraCodecs.LateBoundIdMapper.class) { // mc>=1.21.4
                    //field.setAccessible(true); // mc>=1.21.4
                    //((ExtraCodecs.LateBoundIdMapper<ResourceLocation, MapCodec<? extends ItemTintSource>>) field.get(null)) // mc>=1.21.4 mc<=1.21.10
                    //((ExtraCodecs.LateBoundIdMapper<Identifier, MapCodec<? extends ItemTintSource>>) field.get(null)) // mc>=1.21.11
                            //.put(ID, MAP_CODEC); // mc>=1.21.4
                    //return; // mc>=1.21.4
                //} // mc>=1.21.4
            //} // mc>=1.21.4
            //BACKEND_INSTANCES.LOGGER.error("Card tint source: item tint source id mapper not found"); // mc>=1.21.4
        //} catch (ReflectiveOperationException | RuntimeException e) { // mc>=1.21.4
            //BACKEND_INSTANCES.LOGGER.error("Card tint source registration failed", e); // mc>=1.21.4
        //} // mc>=1.21.4
    //} // mc>=1.21.4
//} // mc>=1.21.4
