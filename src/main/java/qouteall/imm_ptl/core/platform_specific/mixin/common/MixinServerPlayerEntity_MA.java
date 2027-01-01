package qouteall.imm_ptl.core.platform_specific.mixin.common;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import qouteall.imm_ptl.core.IPPerServerInfo;
import qouteall.imm_ptl.core.chunk_loading.ImmPtlChunkTracking;
import qouteall.imm_ptl.core.mc_utils.ServerTaskList;
import qouteall.imm_ptl.core.portal.custom_portal_gen.CustomPortalGenManager;
import qouteall.imm_ptl.core.teleportation.ServerTeleportationManager;

import java.util.Set;

@Mixin(ServerPlayer.class)
public class MixinServerPlayerEntity_MA {
    @Inject(
        method = "Lnet/minecraft/server/level/ServerPlayer;teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/server/level/ServerPlayer;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void onChangeDimensionByVanilla(
        TeleportTransition teleportTransition, CallbackInfoReturnable<ServerPlayer> cir
    ) {
        ServerPlayer this_ = (ServerPlayer) (Object) this;

        // only do the dimension-change cleanup when actually changing dimension;
        // doing it for same-dimension teleports makes the client drop and
        // reload every chunk around the player
        ServerLevel toWorld = teleportTransition.newLevel();
        boolean crossDimension = toWorld != null && this_.level() != toWorld;
        if (crossDimension) {
            onBeforeDimensionTravel(this_);
        }

        // route cross-dimension teleports (e.g. /tp) through the seamless
        // portal teleport instead of vanilla's respawn-packet dimension change
        if (crossDimension && this_.isAlive()) {
            // load the landing area first so the client has terrain data
            // ready when it switches to this dimension
            BlockPos targetPos = BlockPos.containing(teleportTransition.position());
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    toWorld.getChunk((targetPos.getX() >> 4) + dx, (targetPos.getZ() >> 4) + dz);
                }
            }

            Set<Relative> relatives = teleportTransition.relatives();
            if (!relatives.contains(Relative.Y_ROT)) {
                this_.setYRot(teleportTransition.yRot());
            }
            if (!relatives.contains(Relative.X_ROT)) {
                this_.setXRot(teleportTransition.xRot());
            }
            Vec3 vel = this_.getDeltaMovement();
            this_.setDeltaMovement(
                relatives.contains(Relative.DELTA_X) ? vel.x : 0,
                relatives.contains(Relative.DELTA_Y) ? vel.y : 0,
                relatives.contains(Relative.DELTA_Z) ? vel.z : 0
            );

            ServerTeleportationManager.of(this_.level().getServer()).forceTeleportPlayer(
                this_, toWorld.dimension(), teleportTransition.position()
            );
            teleportTransition.postTeleportTransition().onTransition(this_);

            cir.setReturnValue(this_);
            cir.cancel();
        }
    }
    
    // update chunk visibility data
    @Inject(
        method = "Lnet/minecraft/server/level/ServerPlayer;teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDLjava/util/Set;FFZ)Z",
        at = @At("HEAD")
    )
    private void onTeleported(
        ServerLevel targetWorld,
        double x,
        double y,
        double z,
        Set<?> relativeMovements,
        float yaw,
        float pitch,
        boolean setCamera,
        CallbackInfoReturnable<Boolean> cir
    ) {
        ServerPlayer this_ = (ServerPlayer) (Object) this;
        
        if (this_.level() != targetWorld) {
            onBeforeDimensionTravel(this_);
        }
    }
    
    private static void onBeforeDimensionTravel(ServerPlayer player) {
        CustomPortalGenManager customPortalGenManager =
            IPPerServerInfo.of(player.level().getServer()).customPortalGenManager;
        
        if (customPortalGenManager != null) {
            customPortalGenManager.onBeforeConventionalDimensionChange(player);
            ImmPtlChunkTracking.removePlayerFromChunkTrackersAndEntityTrackers(player);
            
            ServerTaskList.of(player.level().getServer()).addTask(() -> {
                customPortalGenManager.onAfterConventionalDimensionChange(player);
                return true;
            });
        }
    }
}
