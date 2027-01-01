package qouteall.imm_ptl.core.mixin.common.collision;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import qouteall.imm_ptl.core.teleportation.ServerTeleportationManager;
import qouteall.q_misc_util.Helper;

@Mixin(ThrownEnderpearl.class)
public class MixinThrownEnderPearl {
    // vanilla teleports the owner when the pearl lands, including across
    // dimensions (which shows the loading screen); route cross-dimension
    // cases through the seamless portal teleport instead
    @Redirect(
        method = "onHit",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayer;teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/server/level/ServerPlayer;"
        )
    )
    private ServerPlayer ip_redirectPearlTeleport(ServerPlayer player, TeleportTransition transition) {
        if (transition.newLevel() != null
            && player.level() != transition.newLevel()
            && !player.isSleeping()) {
            Helper.log("Doing cross-dimensional ender pearl teleportation");
            // load the landing area first so the client has terrain data
            // ready when it switches to this dimension
            BlockPos targetPos = BlockPos.containing(transition.position());
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    transition.newLevel().getChunk((targetPos.getX() >> 4) + dx, (targetPos.getZ() >> 4) + dz);
                }
            }
            Entity result = ServerTeleportationManager.teleportEntityGeneral(
                player, transition.position(), transition.newLevel()
            );
            return result instanceof ServerPlayer serverPlayer ? serverPlayer : player;
        }
        return player.teleport(transition);
    }
}
