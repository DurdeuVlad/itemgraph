package com.itemgraph.neoforge.mixin;

import com.google.gson.JsonObject;
import com.itemgraph.audit.ShiftClickedResult;
import com.itemgraph.audit.TransformationCapture;
import com.itemgraph.audit.TransformationEvidence;
import com.itemgraph.canon.ItemCanonicalizer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.SmithingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmithingRecipe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;

/**
 * Smithing has no documented NeoForge event for the take boundary, so the
 * capture point is {@link SmithingMenu#onTake} on the result slot — the same
 * authoritative consumption point the vanilla menu uses. At HEAD the input
 * slots still hold the stacks about to be consumed.
 */
@Mixin(SmithingMenu.class)
public abstract class SmithingMenuMixin {

    @Shadow
    private RecipeHolder<SmithingRecipe> selectedRecipe;

    @Inject(method = "onTake", at = @At("HEAD"))
    private void itemgraph$recordSmithing(Player player, ItemStack onTakeStack, CallbackInfo ci) {
        if (player == null || player.level().isClientSide()) {
            return;
        }
        ItemStack resultStack = ShiftClickedResult.taken(player, onTakeStack);
        if (resultStack.isEmpty()) {
            return;
        }
        ItemCombinerMenuAccessor menu = (ItemCombinerMenuAccessor) this;
        var inputs = new ArrayList<TransformationEvidence.ItemAmount>();
        for (int slot = 0; slot < 3; slot++) {
            ItemStack input = menu.itemgraph$getInputSlots().getItem(slot);
            if (input != null && !input.isEmpty()) {
                // Vanilla takes one item from each input stack per result.
                inputs.add(new TransformationEvidence.ItemAmount(
                        ItemCanonicalizer.canonicalizeStack(input), 1));
            }
        }
        double[] position = {player.getX(), player.getY(), player.getZ()};
        String[] level = {player.level().dimension().location().toString()};
        // ContainerLevelAccess.evaluate() wraps the BiFunction's return in
        // Optional.of(...), which throws NPE on a null return and aborts this
        // listener mid-dispatch - the return value is unused, any non-null
        // sentinel is enough.
        menu.itemgraph$getAccess().evaluate((lvl, pos) -> {
            position[0] = pos.getX();
            position[1] = pos.getY();
            position[2] = pos.getZ();
            level[0] = lvl.dimension().location().toString();
            return Boolean.TRUE;
        });
        JsonObject extra = new JsonObject();
        if (selectedRecipe != null) {
            extra.addProperty("smithing_recipe", selectedRecipe.id().toString());
        }
        TransformationCapture.submit("SMITHING",
                player.getUUID().toString(), player.getGameProfile().getName(),
                level[0], position[0], position[1], position[2],
                inputs, false,
                new TransformationEvidence.ItemAmount(
                        ItemCanonicalizer.canonicalizeStack(resultStack), resultStack.getCount()),
                TransformationEvidence.Outcome.COMPLETED, "smithing_table",
                "NeoForge mixin SmithingMenu.onTake", extra);
    }
}
