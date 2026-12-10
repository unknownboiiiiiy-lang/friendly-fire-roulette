package com.friendlyfire.roulette.mixin;

import com.friendlyfire.roulette.FriendlyFireRouletteMod;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Fabric API has no "block placed" event, so hook the place method of block items.
 * Used by the Block Tax rule. Runs on the server only (ServerPlayer check).
 */
@Mixin(BlockItem.class)
public abstract class BlockItemMixin {

    @Inject(method = "place", at = @At("RETURN"), require = 0)
    private void friendlyFireRoulette$afterPlace(BlockPlaceContext context,
                                                 CallbackInfoReturnable<InteractionResult> cir) {
        if (cir.getReturnValue().consumesAction() && context.getPlayer() instanceof ServerPlayer player) {
            FriendlyFireRouletteMod.onBlockPlaced(player);
        }
    }
}
