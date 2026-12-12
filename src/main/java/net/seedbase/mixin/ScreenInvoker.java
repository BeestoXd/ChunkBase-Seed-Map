package net.seedbase.mixin;

import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Lets the Preview tab rebuild the Create World screen so the World tab's seed box shows a new seed. */
@Mixin(Screen.class)
public interface ScreenInvoker {
    @Invoker("rebuildWidgets")
    void seedbase$rebuildWidgets();
}
