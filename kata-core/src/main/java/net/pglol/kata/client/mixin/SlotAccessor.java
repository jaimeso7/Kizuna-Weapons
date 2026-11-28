package net.pglol.kata.client.mixin;

import net.minecraft.screen.slot.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Moving a slot on screen (where it's drawn and clicked; the server doesn't care where). */
@Mixin(Slot.class)
public interface SlotAccessor {
    @Mutable
    @Accessor("x")
    void kata$setX(int x);

    @Mutable
    @Accessor("y")
    void kata$setY(int y);
}
