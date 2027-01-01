package qouteall.imm_ptl.core.portal;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import qouteall.imm_ptl.core.IPGlobal;
import qouteall.imm_ptl.core.McHelper;
import qouteall.imm_ptl.core.portal.shape.BoxPortalShape;
import qouteall.q_misc_util.platform.event.ServerTickEvents;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Converts vanilla end portals that spawn inside the End (the exit portal
 * on the bedrock fountain) and end gateways into immersive portals,
 * so their destinations can be seen through before stepping in.
 * The stronghold end portal already gets converted when the last eye
 * is inserted (see MixinEnderEyeItem), so it is not handled here.
 */
public class VanillaEndPortalConverter {
    private static final Logger LOGGER = LogUtils.getLogger();

    private static final int SCAN_INTERVAL_TICKS = 20;
    private static final int DEST_UPDATE_INTERVAL_TICKS = 100;
    private static final int SCAN_RADIUS = 48;
    // getPortalPosition may load/create chunks on the far side, do not retry constantly
    private static final long GATEWAY_RETRY_INTERVAL = 600;

    public static final String RETURN_PORTAL_TAG = "imm_ptl:end_return_portal";
    public static final String GATEWAY_PORTAL_TAG = "imm_ptl:end_gateway";

    private static final Map<BlockPos, Long> gatewayAttempts = new HashMap<>();

    private static final int[][] NEIGHBOR_OFFSETS = {
        {1, 0, 0}, {-1, 0, 0},
        {0, 1, 0}, {0, -1, 0},
        {0, 0, 1}, {0, 0, -1}
    };

    public static void init() {
        ServerTickEvents.END_SERVER_TICK.register(VanillaEndPortalConverter::onServerTick);
    }

    private static void onServerTick(MinecraftServer server) {
        if (IPGlobal.endPortalMode == IPGlobal.EndPortalMode.vanilla) {
            return;
        }

        if (server.getTickCount() % DEST_UPDATE_INTERVAL_TICKS == 0) {
            updateReturnPortalDestinations(server);
        }

        if (server.getTickCount() % SCAN_INTERVAL_TICKS != 0) {
            return;
        }

        ServerLevel endLevel = server.getLevel(Level.END);
        if (endLevel == null) {
            return;
        }

        for (ServerPlayer player : endLevel.players()) {
            scanAroundPlayer(endLevel, player);
        }
    }

    // the return portal destination is a single shared point, so point it at the
    // spawn of the player nearest to it (singleplayer: the player).
    // this also raises portals converted before the destination was raised.
    private static void updateReturnPortalDestinations(MinecraftServer server) {
        ServerLevel endLevel = server.getLevel(Level.END);
        if (endLevel == null || endLevel.players().isEmpty()) {
            return;
        }

        for (Entity entity : endLevel.getAllEntities()) {
            if (!(entity instanceof EndPortalEntity portal)
                || !Objects.equals(portal.portalTag, RETURN_PORTAL_TAG)) {
                continue;
            }

            ServerPlayer nearest = null;
            double nearestDist = Double.MAX_VALUE;
            for (ServerPlayer player : endLevel.players()) {
                double dist = player.position().distanceToSqr(portal.getOriginPos());
                if (dist < nearestDist) {
                    nearestDist = dist;
                    nearest = player;
                }
            }
            if (nearest == null) {
                continue;
            }

            TeleportTransition transition = nearest.findRespawnPositionAndUseSpawnBlock(false, TeleportTransition.DO_NOTHING);
            if (transition == null) {
                continue;
            }

            Vec3 desiredDest = transition.position().add(0, 2.5, 0);
            // the vanilla spawn position can jiggle by a bit between calls,
            // only move the portal when it actually changes places
            if (portal.getDestPos().distanceToSqr(desiredDest) > 1.0
                || portal.getDestDim() != transition.newLevel().dimension()) {
                portal.setDestination(desiredDest);
                portal.setDestDim(transition.newLevel().dimension());
                portal.reloadAndSyncToClientNextTick();
                LOGGER.info("End return portal destination updated -> {} ({}) for player {}",
                    desiredDest, transition.newLevel().dimension(), nearest.getName().getString());
            }
        }
    }

    private static void scanAroundPlayer(ServerLevel level, ServerPlayer player) {
        BlockPos center = player.blockPosition();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        for (int x = center.getX() - SCAN_RADIUS; x <= center.getX() + SCAN_RADIUS; x++) {
            for (int z = center.getZ() - SCAN_RADIUS; z <= center.getZ() + SCAN_RADIUS; z++) {
                if (!level.hasChunkAt(x >> 4, z >> 4)) {
                    continue;
                }
                for (int y = center.getY() - SCAN_RADIUS; y <= center.getY() + SCAN_RADIUS; y++) {
                    cursor.set(x, y, z);
                    BlockState state = level.getBlockState(cursor);
                    if (state.is(Blocks.END_GATEWAY)) {
                        tryConvertGateway(level, cursor.immutable());
                    }
                    else if (state.is(Blocks.END_PORTAL)) {
                        convertReturnPortal(level, cursor.immutable());
                    }
                }
            }
        }
    }

    private static void convertReturnPortal(ServerLevel level, BlockPos seed) {
        Set<BlockPos> cluster = collectEndPortalCluster(level, seed);
        if (cluster.isEmpty()) {
            return;
        }

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockPos pos : cluster) {
            minX = Math.min(minX, pos.getX());
            minY = Math.min(minY, pos.getY());
            minZ = Math.min(minZ, pos.getZ());
            maxX = Math.max(maxX, pos.getX());
            maxY = Math.max(maxY, pos.getY());
            maxZ = Math.max(maxZ, pos.getZ());
        }

        Vec3 portalCenter = new Vec3(
            (minX + maxX + 1) / 2.0,
            minY + 0.5,
            (minZ + maxZ + 1) / 2.0
        );

        // vanilla sends you back to your respawn point; use the level respawn data
        // as the single static destination for everyone.
        // Players then get corrected to their personal spawn in EndPortalEntity.
        LevelData.RespawnData respawnData = level.getRespawnData();
        ResourceKey<Level> destDim = respawnData.dimension();
        BlockPos destPos = respawnData.pos();
        if (level.getServer().getLevel(destDim) == null) {
            return;
        }

        boolean alreadyConverted = !McHelper.findEntitiesRough(
            EndPortalEntity.class, level, portalCenter, 4,
            portal -> portal.getDestDim() == destDim
        ).isEmpty();

        // always swap the vanilla blocks out, even if a portal entity is
        // already here (e.g. exit portal regenerated after a dragon respawn
        // while the old entity was still around); reuse it instead of duplicating
        for (BlockPos pos : cluster) {
            level.setBlock(pos, placeholderState(), 2);
        }

        if (alreadyConverted) {
            LOGGER.info("End return portal blocks at {} swapped out, reusing existing portal", portalCenter);
            return;
        }

        EndPortalEntity portal = EndPortalEntity.ENTITY_TYPE.create(level, EntitySpawnReason.COMMAND);
        if (portal == null) {
            return;
        }
        portal.setOriginPos(portalCenter);
        // raised so arrivals land above the ground at spawn instead of inside it,
        // and the view sits higher in the frame
        portal.setDestination(Vec3.atBottomCenterOf(destPos).add(0, 2.5, 0));
        portal.setDestDim(destDim);
        portal.setAxisW(new Vec3(0, 0, 1));
        portal.setAxisH(new Vec3(1, 0, 0));
        // width runs along axisW (z), height runs along axisH (x), same as the stronghold portal
        portal.setWidth(maxZ - minZ + 1);
        portal.setHeight(maxX - minX + 1);
        portal.portalTag = RETURN_PORTAL_TAG;
        McHelper.spawnServerEntity(portal);

        LOGGER.info("Converted end return portal at {} ({} blocks) -> {} {}", portalCenter, cluster.size(), destDim, destPos);
    }

    private static Set<BlockPos> collectEndPortalCluster(ServerLevel level, BlockPos seed) {
        Set<BlockPos> cluster = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        cluster.add(seed);
        queue.add(seed);

        while (!queue.isEmpty() && cluster.size() < 512) {
            BlockPos current = queue.poll();
            for (int[] offset : NEIGHBOR_OFFSETS) {
                BlockPos neighbor = current.offset(offset[0], offset[1], offset[2]);
                if (cluster.contains(neighbor)) {
                    continue;
                }
                if (level.getBlockState(neighbor).is(Blocks.END_PORTAL)) {
                    cluster.add(neighbor);
                    queue.add(neighbor);
                }
            }
        }
        return cluster;
    }

    private static void tryConvertGateway(ServerLevel level, BlockPos pos) {
        if (!level.getBlockState(pos).is(Blocks.END_GATEWAY)) {
            return;
        }
        if (!(level.getBlockEntity(pos) instanceof TheEndGatewayBlockEntity gateway)) {
            return;
        }
        long now = level.getGameTime();
        Long lastAttempt = gatewayAttempts.get(pos);
        if (lastAttempt != null && now - lastAttempt < GATEWAY_RETRY_INTERVAL) {
            return;
        }
        gatewayAttempts.put(pos, now);

        if (gateway.isSpawning()) {
            // let the spawn animation finish first, next scan will retry
            LOGGER.info("End gateway at {} is still spawning, retrying later", pos);
            return;
        }

        // this also creates the far gateway if this one does not have an exit yet,
        // same as stepping in would
        Vec3 vanillaDest = gateway.getPortalPosition(level, pos);
        if (vanillaDest == null) {
            LOGGER.info("End gateway at {} has no vanilla destination yet, skipping for now", pos);
            return;
        }

        BlockPos farPos = findFarGatewayBlock(level, vanillaDest);
        if (farPos == null || farPos.equals(pos)) {
            LOGGER.info("End gateway at {}: far gateway not found near vanilla destination {}, retrying later", pos, vanillaDest);
            return;
        }

        // pair them up: the far end leads back to this one, whatever its own exit was
        convertGatewayBlock(level, farPos, Vec3.atCenterOf(pos));
        convertGatewayBlock(level, pos, Vec3.atCenterOf(farPos));
        gatewayAttempts.remove(pos);
        gatewayAttempts.remove(farPos);

        LOGGER.info("Converted end gateway pair {} <-> {}", pos, farPos);
    }

    private static BlockPos findFarGatewayBlock(ServerLevel level, Vec3 vanillaDest) {
        BlockPos around = BlockPos.containing(vanillaDest);

        // for non-exact gateways the vanilla destination is the ground near
        // the far gateway, not the gateway block itself, and that chunk
        // may not be loaded yet
        int centerChunkX = around.getX() >> 4;
        int centerChunkZ = around.getZ() >> 4;
        for (int cx = centerChunkX - 1; cx <= centerChunkX + 1; cx++) {
            for (int cz = centerChunkZ - 1; cz <= centerChunkZ + 1; cz++) {
                level.getChunk(cx, cz);
            }
        }

        BlockPos nearestGateway = null;
        double nearestGatewayDist = Double.MAX_VALUE;
        BlockPos nearestPlaceholder = null;
        double nearestPlaceholderDist = Double.MAX_VALUE;

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int x = around.getX() - 8; x <= around.getX() + 8; x++) {
            for (int y = around.getY() - 12; y <= around.getY() + 12; y++) {
                for (int z = around.getZ() - 8; z <= around.getZ() + 8; z++) {
                    cursor.set(x, y, z);
                    Block block = level.getBlockState(cursor).getBlock();
                    double dist = cursor.distSqr(around);
                    if (block == Blocks.END_GATEWAY && dist < nearestGatewayDist) {
                        nearestGatewayDist = dist;
                        nearestGateway = cursor.immutable();
                    }
                    else if (block == PortalPlaceholderBlock.instance && dist < nearestPlaceholderDist) {
                        nearestPlaceholderDist = dist;
                        nearestPlaceholder = cursor.immutable();
                    }
                }
            }
        }

        if (nearestGateway != null) {
            return nearestGateway;
        }
        if (nearestPlaceholder != null) {
            // only count placeholders that are already converted gateways
            boolean hasGatewayPortal = !McHelper.findEntitiesRough(
                EndPortalEntity.class, level, Vec3.atCenterOf(nearestPlaceholder), 2,
                portal -> Objects.equals(portal.portalTag, GATEWAY_PORTAL_TAG)
            ).isEmpty();
            if (hasGatewayPortal) {
                return nearestPlaceholder;
            }
        }
        return null;
    }

    private static void convertGatewayBlock(ServerLevel level, BlockPos pos, Vec3 destCenter) {
        boolean alreadyConverted = !McHelper.findEntitiesRough(
            EndPortalEntity.class, level, Vec3.atCenterOf(pos), 2,
            portal -> Objects.equals(portal.portalTag, GATEWAY_PORTAL_TAG)
        ).isEmpty();

        BlockState state = level.getBlockState(pos);
        if (state.is(Blocks.END_GATEWAY)) {
            level.setBlock(pos, placeholderState(), 2);
        }
        else if (!state.is(PortalPlaceholderBlock.instance)) {
            return;
        }

        if (alreadyConverted) {
            return;
        }

        EndPortalEntity portal = EndPortalEntity.ENTITY_TYPE.create(level, EntitySpawnReason.COMMAND);
        if (portal == null) {
            return;
        }
        portal.setOriginPos(Vec3.atCenterOf(pos));
        portal.setDestination(destCenter);
        portal.setDestDim(Level.END);
        portal.setAxisW(new Vec3(1, 0, 0));
        portal.setAxisH(new Vec3(0, 1, 0));
        portal.setWidth(1);
        portal.setHeight(1);
        portal.setThickness(1);
        // a gateway block can be entered from any side, so use a little box instead of a flat plane
        portal.setPortalShape(BoxPortalShape.FACING_OUTWARDS);
        portal.setScaling(1);
        portal.setTeleportChangesScale(false);
        portal.setInteractable(false);
        portal.setCrossPortalCollisionEnabled(false);
        portal.setFuseView(true);
        portal.portalTag = GATEWAY_PORTAL_TAG;
        McHelper.spawnServerEntity(portal);
    }

    private static BlockState placeholderState() {
        return PortalPlaceholderBlock.instance.defaultBlockState()
            .setValue(PortalPlaceholderBlock.AXIS, Direction.Axis.Y);
    }
}
