package net.seedbase.mixin;

import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Shows a seed that was picked in the Preview tab in the seed field of the World tab. */
@Mixin(targets = "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen$WorldTab")
public class CreateWorldSeedFieldMixin {
    @Shadow
    @Final
    private EditBox seedEdit;

    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void seedbase$followSeed(CreateWorldScreen screen, CallbackInfo ci) {
        screen.getUiState().addListener(state -> {
            if (!seedEdit.getValue().equals(state.getSeed())) seedEdit.setValue(state.getSeed());
        });
    }
}
