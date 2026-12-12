package net.seedbase.mixin;

import net.minecraft.client.gui.components.tabs.MenuTabBar;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.seedbase.gui.SeedPreviewTab;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adds the Preview tab (seed map preview and seed finder) after Game, World and More (#60). */
@Mixin(CreateWorldScreen.class)
public abstract class CreateWorldScreenMixin {
    @Shadow
    private MenuTabBar tabNavigationBar;

    @Redirect(method = "init", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/components/tabs/MenuTabBar$Builder;build()Lnet/minecraft/client/gui/components/tabs/MenuTabBar;"))
    private MenuTabBar seedbase$addPreviewTab(MenuTabBar.Builder builder) {
        return builder.addTab(SeedPreviewTab.TITLE, new SeedPreviewTab((CreateWorldScreen) (Object) this)).build();
    }

    /** Coming back from the map preview, the seed finder or a re-roll, land on the Preview tab again. */
    @Inject(method = "init", at = @At("TAIL"))
    private void seedbase$reselectPreviewTab(CallbackInfo ci) {
        if (SeedPreviewTab.consumeReselect()) {
            this.tabNavigationBar.selectTab(SeedPreviewTab.TAB_INDEX, false);
        }
    }
}
