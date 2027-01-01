package qouteall.imm_ptl.core.portal;

import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.block.EndPortalBlock;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.level.levelgen.feature.EndPlatformFeature;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.apache.commons.lang3.Validate;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import qouteall.imm_ptl.core.IPGlobal;
import qouteall.imm_ptl.core.McHelper;
import qouteall.imm_ptl.core.ducks.IEEntity;
import qouteall.imm_ptl.core.mixin.common.miscellaneous.IEEndDragonFight;
import qouteall.imm_ptl.core.portal.animation.NormalAnimation;
import qouteall.imm_ptl.core.portal.animation.RotationAnimation;
import qouteall.imm_ptl.core.portal.shape.BoxPortalShape;
import qouteall.q_misc_util.Helper;
import qouteall.q_misc_util.platform.event.ServerTickEvents;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public class EndPortalEntity extends Portal {
    private static final Logger LOGGER = LogManager.getLogger(EndPortalEntity.class);
    
    public static final EntityType<EndPortalEntity> ENTITY_TYPE =
        createPortalEntityType(EndPortalEntity::new);
    public static final String PORTAL_TAG_VIEW_BOX = "view_box";
    
    private static final double BOX_PORTAL_SIDE_LEN = 3;
    private static final double BOX_PORTAL_HEIGHT = 1.5;

    // entities currently in custom slow fall from an end portal.
    // this is not the vanilla slow falling effect: falling speed is capped
    // in code and fall distance is reset every tick (so no fall damage),
    // until the entity lands.
    private static final Map<UUID, Entity> customSlowFall = new HashMap<>();
    private static final double CUSTOM_SLOW_FALL_SPEED = 0.94;
    private static boolean localPlayerCustomSlowFall = false;
    private static ResourceKey<Level> lastClientDimension = null;

    // box portals deliver you inside the far box, which would immediately
    // trigger the far portal again; remember the last gateway trip per entity
    // and only allow the next one once they have left the box (or a timeout passes)
    private static final Map<UUID, Long> lastGatewayTeleport = new HashMap<>();

    public static void init() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (customSlowFall.isEmpty()) {
                return;
            }

            for (Entity entity : new ArrayList<>(customSlowFall.values())) {
                if (entity.isRemoved() || entity.onGround()) {
                    entity.resetFallDistance();
                    customSlowFall.remove(entity.getUUID());
                    continue;
                }

                Vec3 vel = entity.getDeltaMovement();
                if (vel.y < -CUSTOM_SLOW_FALL_SPEED) {
                    entity.setDeltaMovement(vel.x, -CUSTOM_SLOW_FALL_SPEED, vel.z);
                }
                entity.resetFallDistance();
            }
        });

        IPGlobal.POST_CLIENT_TICK_EVENT.register(() -> {
            LocalPlayer player = Minecraft.getInstance().player;
            if (player == null) {
                localPlayerCustomSlowFall = false;
                lastClientDimension = null;
                return;
            }

            // falling straight through a portal fast enough can skip the
            // colliding-portal check in tickClient; arriving in a new
            // dimension while falling is a reliable backstop
            ResourceKey<Level> dimension = player.level().dimension();
            if (lastClientDimension != null && dimension != lastClientDimension
                && player.getDeltaMovement().y < 0) {
                localPlayerCustomSlowFall = true;
            }
            lastClientDimension = dimension;

            if (!localPlayerCustomSlowFall) {
                return;
            }
            if (player.onGround()) {
                player.resetFallDistance();
                localPlayerCustomSlowFall = false;
                return;
            }

            Vec3 vel = player.getDeltaMovement();
            if (vel.y < -CUSTOM_SLOW_FALL_SPEED) {
                player.setDeltaMovement(vel.x, -CUSTOM_SLOW_FALL_SPEED, vel.z);
            }
            player.resetFallDistance();
        });
    }
    
    public EndPortalEntity(
        EntityType<?> entityType,
        Level world
    ) {
        super(entityType, world);
        
        setCrossPortalCollisionEnabled(false);
    }
    
    public static void onEndPortalComplete(ServerLevel world, Vec3 portalCenter) {
        ServerLevel endDim = world.getServer().getLevel(Level.END);
        if (endDim == null) {
            // there is no end dimension (custom preset can remove the end dimension)
            return;
        }
        
        IPGlobal.EndPortalMode endPortalMode = IPGlobal.endPortalMode;
        if (endPortalMode == IPGlobal.EndPortalMode.normal) {
            generateClassicalEndPortal(world, new Vec3(0, 120, 0), portalCenter);
        }
        else if (endPortalMode == IPGlobal.EndPortalMode.toObsidianPlatform) {
            BlockPos endSpawnPos = ServerLevel.END_SPAWN_POINT;
            generateClassicalEndPortal(world,
                Vec3.atCenterOf(endSpawnPos).add(0, 1, 0), portalCenter
            );
        }
        else if (endPortalMode == IPGlobal.EndPortalMode.scaledView) {
            generateScaledViewEndPortal(world, portalCenter, false);
        }
        else if (endPortalMode == IPGlobal.EndPortalMode.scaledViewRotating) {
            generateScaledViewEndPortal(world, portalCenter, true);
        }
        else {
            LOGGER.error("End portal mode abnormal");
        }
        
        // for toObsidianPlatform mode, if the platform does not get generated before
        // going through portal, the player may fall into void
        doCreateEndPlatform(world);
        
        // update dragon fight info
        EnderDragonFight dragonFight = world.getDragonFight();
        if (dragonFight == null) {
            return;
        }
        if (((IEEndDragonFight) dragonFight).ip_getNeedsStateScanning()) {
            ((IEEndDragonFight) dragonFight).ip_scanState();
        }
    }
    
    /**
     * {@link EndPortalBlock#getPortalDestination}
     */
    private static void doCreateEndPlatform(ServerLevel world) {
        EndPlatformFeature.createEndPlatform(
            world, BlockPos.containing(Vec3.atBottomCenterOf(ServerLevel.END_SPAWN_POINT)).below(),
            true
        );
    }
    
    private static void generateClassicalEndPortal(ServerLevel world, Vec3 destination, Vec3 portalCenter) {
        Portal portal = new EndPortalEntity(EndPortalEntity.ENTITY_TYPE, world);
        
        portal.setPos(portalCenter.x, portalCenter.y, portalCenter.z);
        
        portal.setDestination(destination);
        
        portal.setDestDim(Level.END);
        
        portal.setAxisW(new Vec3(0, 0, 1));
        portal.setAxisH(new Vec3(1, 0, 0));
        
        portal.setWidth(3);
        portal.setHeight(3);
        
        world.addFreshEntity(portal);
    }
    
    private static void generateScaledViewEndPortal(
        ServerLevel world, Vec3 frameCenter, boolean hasAnimation
    ) {
        ServerLevel endWorld = world.getServer().getLevel(Level.END);
        Validate.notNull(endWorld, "End dimension is not loaded");
        
        double sideLen = BOX_PORTAL_SIDE_LEN;
        double otherSideSideLen = 18 * 16; // 18 chunks
        double height = BOX_PORTAL_HEIGHT;
        final Vec3 viewBoxSize = new Vec3(sideLen, height, sideLen);
        final double scale = otherSideSideLen / sideLen;
        
        AABB thisSideBox = Helper.getBoxByBottomPosAndSize(
            frameCenter.add(0, 0.2, 0), viewBoxSize
        );
        AABB otherSideBox = Helper.getBoxByBottomPosAndSize(
            new Vec3(0, 0, 0),
            viewBoxSize.scale(scale)
        );
        
        Vec3 portalCenter = thisSideBox.getCenter();
        
        EndPortalEntity portal = EndPortalEntity.ENTITY_TYPE.create(world, EntitySpawnReason.COMMAND);
        assert portal != null;
        
        portal.setOriginPos(portalCenter);
        portal.setDestDim(endWorld.dimension());
        portal.setDestination(otherSideBox.getCenter());
        
        portal.setAxisW(new Vec3(1, 0, 0));
        portal.setAxisH(new Vec3(0, 1, 0));
        portal.setWidth(sideLen);
        portal.setHeight(height);
        portal.setThickness(sideLen);
        
        portal.setPortalShape(BoxPortalShape.FACING_OUTWARDS);
        
        portal.setScaling(scale);
        portal.setTeleportChangesScale(false);
        portal.portalTag = PORTAL_TAG_VIEW_BOX;
        portal.setInteractable(false);
        portal.setCrossPortalCollisionEnabled(false);
        portal.setFuseView(true);
        
        if (hasAnimation) {
            Vec3 rotationCenter = portalCenter;
            portal.addThisSideAnimationDriver(
                new RotationAnimation.Builder()
                    .setDegreesPerTick(0.5)
                    .setInitialOffset(Vec3.ZERO)
                    .setRotationAxis(new Vec3(0, 1, 0))
                    .setStartGameTime(world.getGameTime())
                    .setEndGameTime(Long.MAX_VALUE)
                    .build()
            );
            
            portal.addThisSideAnimationDriver(
                NormalAnimation.createOscillationAnimation(
                    new Vec3(0, 0.3, 0),
                    100,
                    world.getGameTime()
                )
            );
        }
        
        McHelper.spawnServerEntity(portal);
    }
    
    @Override
    public void tick() {
        super.tick();
        
        if (level().isClientSide()) {
            tickClient();
        }
    }
    
    @Environment(EnvType.CLIENT)
    private void tickClient() {
        LocalPlayer collidingPlayer = Minecraft.getInstance().player;
        if (collidingPlayer != null && ((IEEntity) collidingPlayer).ip_getCollidingPortal() == this) {
            localPlayerCustomSlowFall = true;
        }
        
        if (isViewBoxPortal()) {
            LocalPlayer player = Minecraft.getInstance().player;
            if (player == null) {
                return;
            }
            
            if (getPortalShape() instanceof BoxPortalShape) {
                Vec3 cameraPosVec = player.getEyePosition(1);
                double dist = this.getDistanceToNearestPointInPortal(cameraPosVec);
                if (dist < 1 && isInBoxPortalTeleportataionRange(cameraPosVec)) {
//                    double mul = Math.min(dist / 2, 0.1);
                    double mul = 0.5;
                    player.setDeltaMovement(
                        player.getDeltaMovement().x * mul,
                        player.getDeltaMovement().y * mul,
                        player.getDeltaMovement().z * mul
                    );
                }
            }
            else if (getNormal().y > 0.5) {
                // legacy behavior
                if (((IEEntity) player).ip_getCollidingPortal() == this) {
                    Vec3 cameraPosVec = player.getEyePosition(1);
                    double dist = this.getDistanceToNearestPointInPortal(cameraPosVec);
                    if (dist < 1) {
                        double mul = dist / 2 + 0.1;
                        player.setDeltaMovement(
                            player.getDeltaMovement().x * mul,
                            player.getDeltaMovement().y * mul,
                            player.getDeltaMovement().z * mul
                        );
                    }
                }
            }
            setFuseView(true);
        }
    }
    
    @Override
    public void onEntityTeleportedOnServer(Entity entity) {
        super.onEntityTeleportedOnServer(entity);
        
        if (shouldAddSlowFalling(entity)) {
            customSlowFall.put(entity.getUUID(), entity);
            // clear fall distance built up before the portal right away, and cap
            // the emerging velocity, otherwise a fast straight fall through the
            // portal can land with damage in the same tick
            entity.resetFallDistance();
            Vec3 vel = entity.getDeltaMovement();
            if (vel.y < -CUSTOM_SLOW_FALL_SPEED) {
                entity.setDeltaMovement(vel.x, -CUSTOM_SLOW_FALL_SPEED, vel.z);
            }
        }
        
        if (Objects.equals(portalTag, VanillaEndPortalConverter.GATEWAY_PORTAL_TAG)) {
            lastGatewayTeleport.put(entity.getUUID(), entity.level().getGameTime());
        }
        
        MinecraftServer server = level().getServer();
        assert server != null;
        ServerLevel endWorld = server.getLevel(Level.END);
        if (endWorld != null) {
            doCreateEndPlatform(endWorld);
        }

        // the return portal in the End statically points at world spawn, so send
        // players on to their own spawn instead, like vanilla does. only when that
        // actually differs from where the portal already brought them.
        if (Objects.equals(portalTag, VanillaEndPortalConverter.RETURN_PORTAL_TAG)
            && entity instanceof ServerPlayer player) {
            TeleportTransition transition = player.findRespawnPositionAndUseSpawnBlock(false, TeleportTransition.DO_NOTHING);
            boolean sameAsPortalDest = transition != null
                && transition.newLevel() == player.level()
                && transition.position().distanceToSqr(getDestPos()) <= 4;
            if (transition != null && !sameAsPortalDest) {
                player.teleport(transition);
            }
        }
        
        // non-player entities follow the other vanilla branch: world spawn,
        // not the player spawn this portal dynamically points at
        if (Objects.equals(portalTag, VanillaEndPortalConverter.RETURN_PORTAL_TAG)
            && !(entity instanceof ServerPlayer)) {
            LevelData.RespawnData respawnData = ((ServerLevel) level()).getRespawnData();
            ServerLevel destLevel = server.getLevel(respawnData.dimension());
            if (destLevel != null) {
                Vec3 targetPos = Vec3.atBottomCenterOf(entity.adjustSpawnLocation(destLevel, respawnData.pos()));
                if (targetPos.distanceToSqr(entity.position()) > 4) {
                    Set<Relative> relatives = Relative.union(Relative.DELTA, Relative.ROTATION);
                    entity.teleport(new TeleportTransition(
                        destLevel, targetPos, Vec3.ZERO,
                        entity.getYRot(), entity.getXRot(),
                        relatives,
                        TeleportTransition.DO_NOTHING
                    ));
                }
            }
        }
    }
    
    private boolean isViewBoxPortal() {
        return Objects.equals(this.portalTag, PORTAL_TAG_VIEW_BOX);
    }
    
    // avoid scale box portal to transform velocity
    @Override
    public Vec3 transformVelocityRelativeToPortal(
        Vec3 originalVelocityRelativeToPortal, Entity entity, Vec3 oldEntityPos
    ) {
        if (isViewBoxPortal()) {
            Vec3 offset = oldEntityPos.subtract(getOriginPos());
            double threshold = 1.0;
            double horizontalDistanceSq = offset.x * offset.x + offset.z * offset.z;
            
            if (horizontalDistanceSq > threshold * threshold) {
                // if far from center, it will likely not land to the end island
                // reset velocity to give player the time to move
                return Vec3.ZERO;
            }
        }
        
        return super.transformVelocityRelativeToPortal(originalVelocityRelativeToPortal, entity, oldEntityPos);
    }
    
    // arrows cannot go through end portal
    // avoid easily snipping end crystals
    @Override
    public boolean canTeleportEntity(Entity entity) {
        if (entity instanceof Arrow) {
            return false;
        }
        
        if (Objects.equals(portalTag, VanillaEndPortalConverter.GATEWAY_PORTAL_TAG)) {
            Long lastTeleport = lastGatewayTeleport.get(entity.getUUID());
            if (lastTeleport != null) {
                long ago = entity.level().getGameTime() - lastTeleport;
                boolean insideBox = getBoundingBox().contains(entity.getEyePosition(1));
                if (ago < 30 || (ago < 200 && insideBox)) {
                    return false;
                }
                lastGatewayTeleport.remove(entity.getUUID());
            }
        }
        
        if (getPortalShape() instanceof BoxPortalShape) {
            if (!isInBoxPortalTeleportataionRange(entity.getEyePosition(1))) {
                return false;
            }
        }
        
        return super.canTeleportEntity(entity);
    }
    
    private boolean shouldAddSlowFalling(Entity entity) {
        if (entity instanceof LivingEntity) {
            if (entity instanceof ServerPlayer player) {
                if (player.gameMode.getGameModeForPlayer() == GameType.CREATIVE) {
                    return false;
                }
                if (player.getItemBySlot(EquipmentSlot.CHEST).getItem() == Items.ELYTRA) {
                    return false;
                }
            }
            return true;
        }
        else {
            return false;
        }
    }
    
    // if the bounding box is too small
    // grouping will fail
    @Override
    public boolean shouldLimitBoundingBox() {
        return false;
    }
    
    @Override
    public void onCollidingWithEntity(Entity entity) {
        // make obsidian platform not generated too late so that player falls down
        if (!level().isClientSide()) {
            if (entity instanceof ServerPlayer) {
                if (IPGlobal.endPortalMode == IPGlobal.EndPortalMode.toObsidianPlatform) {
                    MinecraftServer server = level().getServer();
                    assert server != null;
                    ServerLevel endWorld = server.getLevel(Level.END);
                    if (endWorld != null) {
                        doCreateEndPlatform(endWorld);
                    }
                }
            }
        }
    }
    
    public boolean isInBoxPortalTeleportataionRange(Vec3 pos) {
        Vec3 offset = pos.subtract(getOriginPos());
        
        double threshold = BOX_PORTAL_SIDE_LEN / 2;
        double horizontalDistanceSq = offset.x * offset.x + offset.z * offset.z;
        return horizontalDistanceSq <= threshold * threshold;
    }
    
}
