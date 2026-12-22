package net.seedbase.mixin;

import com.llamalad7.mixinextras.injector.ModifyReceiver;
import net.minecraft.client.gui.components.tabs.MenuTabBar;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.seedbase.gui.preview.SeedPreviewTab;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Adds the Preview tab. Without it the screen still works, so another mod that changes the tabs is no reason to crash. */
@Mixin(CreateWorldScreen.class)
public class CreateWorldScreenMixin {
    @ModifyReceiver(
            method = "init",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/components/tabs/MenuTabBar$Builder;build()Lnet/minecraft/client/gui/components/tabs/MenuTabBar;"
            ),
            require = 0
    )
    private MenuTabBar.Builder seedbase$addPreviewTab(MenuTabBar.Builder builder) {
        return builder.addTab(SeedPreviewTab.TITLE, new SeedPreviewTab((CreateWorldScreen) (Object) this));
    }
}
