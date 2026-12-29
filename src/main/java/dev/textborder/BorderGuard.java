package dev.textborder;

import io.papermc.paper.event.entity.EntityMoveEvent;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.util.Vector;

/**
 * Makes the wall solid. Nearby players are sent invisible barrier blocks just outside the wall
 * (only on their screen), so walking into it feels like a real wall with no rubber-banding.
 * The server checks every move as well, so a modified client cannot get through.
 */
final class BorderGuard implements Listener {
    private static final double HALF_WIDTH = 0.3;

    private record Pos(int x, int y, int z) {}

    private final Border border;
    private final Ripples ripples;
    private final boolean containMobs;
    private final double knockback;
    private final Map<UUID, Set<Pos>> fakes = new HashMap<>();
    /** Clicking a fake block can make it vanish on the player's screen, so send it again until this tick. */
    private final Map<UUID, Long> resendUntil = new HashMap<>();
    private final Map<UUID, Long> nextShock = new HashMap<>();
    private final Set<UUID> touching = new HashSet<>();
    private final BlockData barrier = Material.BARRIER.createBlockData();
    private final BlockData wetBarrier = Material.BARRIER.createBlockData();

    BorderGuard(TextBorderPlugin plugin, Border border, Ripples ripples) {
        this.ripples = ripples;
        this.border = border;
        knockback = Border.clamp(plugin.getConfig().getDouble("knockback", 0.9), 0, 4);
        containMobs = plugin.getConfig().getBoolean("contain-mobs", true);
        if (wetBarrier instanceof Waterlogged w) w.setWaterlogged(true);
    }

    private boolean held(Player p) {
        return border.active(p.getWorld()) && p.getGameMode() != GameMode.SPECTATOR
            && !p.hasPermission("textborder.bypass");
    }

    void tick() {
        if (border.now % 2 == 0) {
            for (Player p : org.bukkit.Bukkit.getOnlinePlayers()) updateBarriers(p);
            for (Player p : org.bukkit.Bukkit.getOnlinePlayers()) checkTouch(p);
        }
        if (border.now % 20 == 0 && border.enabled && border.world != null) {
            for (Player p : border.world.getPlayers()) {
                if (held(p) && !border.inside(p.getLocation(), 0)) bringBack(p);
            }
        }
    }

    // ---- fake barrier blocks ----

    private void updateBarriers(Player p) {
        Set<Pos> want = new HashSet<>();
        if (held(p) && !p.isDead()) {
            Location l = p.getLocation();
            int px = l.getBlockX(), py = l.getBlockY(), pz = l.getBlockZ();
            // Fast players need a deeper patch so they never outrun it.
            int r = p.isGliding() || p.isFlying() || p.isInsideVehicle() ? 6 : 4;
            for (int x = px - r; x <= px + r; x++) {
                for (int z = pz - r; z <= pz + r; z++) {
                    if (border.blockInside(x, z) || !touchesInside(x, z)) continue;
                    if (!p.getWorld().isChunkLoaded(x >> 4, z >> 4)) continue;
                    for (int y = py - 3; y <= py + 4; y++) {
                        if (p.getWorld().getBlockAt(x, y, z).isPassable()) want.add(new Pos(x, y, z));
                    }
                }
            }
        }
        Set<Pos> have = fakes.computeIfAbsent(p.getUniqueId(), u -> new HashSet<>());
        for (Iterator<Pos> it = have.iterator(); it.hasNext(); ) {
            Pos b = it.next();
            if (want.contains(b)) continue;
            it.remove();
            Location at = new Location(p.getWorld(), b.x, b.y, b.z);
            if (at.isChunkLoaded()) p.sendBlockChange(at, at.getBlock().getBlockData());
        }
        boolean resend = border.now % 40 == 0 || resendUntil.getOrDefault(p.getUniqueId(), 0L) >= border.now;
        for (Pos b : want) {
            if (!have.add(b) && !resend) continue;
            Location at = new Location(p.getWorld(), b.x, b.y, b.z);
            p.sendBlockChange(at, at.getBlock().getType() == Material.WATER ? wetBarrier : barrier);
        }
    }

    /** True for the single layer of blocks right outside the wall, corners included. */
    private boolean touchesInside(int x, int z) {
        return x >= border.minX() - 1 && x <= border.maxX() && z >= border.minZ() - 1 && z <= border.maxZ();
    }

    void clearBarriers() {
        for (Player p : org.bukkit.Bukkit.getOnlinePlayers()) {
            Set<Pos> have = fakes.remove(p.getUniqueId());
            if (have == null) continue;
            for (Pos b : have) {
                Location at = new Location(p.getWorld(), b.x, b.y, b.z);
                if (at.isChunkLoaded()) p.sendBlockChange(at, at.getBlock().getBlockData());
            }
        }
        fakes.clear();
    }

    // ---- shocks ----

    /** A shock when a player bumps into the wall, and again every so often while they keep pushing. */
    private void checkTouch(Player p) {
        UUID id = p.getUniqueId();
        Location l = p.getLocation();
        int wall = -1;
        if (held(p) && !p.isDead() && !border.moving() && border.inside(l, 0)) {
            double[] gap = {l.getZ() - border.minZ(), border.maxZ() - l.getZ(), l.getX() - border.minX(), border.maxX() - l.getX()};
            for (int i = 0; i < 4; i++) if (gap[i] < HALF_WIDTH + 0.03 && (wall < 0 || pushing(p, i))) wall = i;
        }
        if (wall < 0) {
            touching.remove(id);
            return;
        }
        boolean first = touching.add(id);
        if (!first && !pushing(p, wall)) return;
        if (!shock(p, wall, wall <= 1 ? l.getX() : l.getZ(), l.getY() + 1.1, 8)) return;
        if (knockback <= 0) return;
        Vector push = switch (wall) {
            case 0 -> new Vector(0, 0, 1);
            case 1 -> new Vector(0, 0, -1);
            case 2 -> new Vector(1, 0, 0);
            default -> new Vector(-1, 0, 0);
        };
        p.setVelocity(push.multiply(knockback).setY(Math.min(0.4, knockback * 0.4)));
        // The same camera jolt as taking damage, without the damage.
        p.sendHurtAnimation(0);
    }

    /** True while the player holds a movement key that points at this wall. */
    private static boolean pushing(Player p, int wall) {
        var in = p.getCurrentInput();
        double forward = (in.isForward() ? 1 : 0) - (in.isBackward() ? 1 : 0);
        double side = (in.isLeft() ? 1 : 0) - (in.isRight() ? 1 : 0);
        double yaw = Math.toRadians(p.getYaw());
        double x = -Math.sin(yaw) * forward + Math.cos(yaw) * side;
        double z = Math.cos(yaw) * forward + Math.sin(yaw) * side;
        return switch (wall) {
            case 0 -> z < -0.3;
            case 1 -> z > 0.3;
            case 2 -> x < -0.3;
            default -> x > 0.3;
        };
    }

    private boolean shock(Player p, int wall, double along, double y, int cooldown) {
        if (nextShock.getOrDefault(p.getUniqueId(), 0L) > border.now) return false;
        nextShock.put(p.getUniqueId(), border.now + cooldown);
        ripples.start(wall, along, y);
        return true;
    }

    /** Punching the wall. */
    @EventHandler
    public void onSwing(PlayerAnimationEvent e) {
        Player p = e.getPlayer();
        if (!held(p)) return;
        Location eye = p.getEyeLocation();
        if (!border.inside(eye, 0)) return;
        Vector dir = eye.getDirection();
        double[] gap = {eye.getZ() - border.z0(border.now), border.z1(border.now) - eye.getZ(),
            eye.getX() - border.x0(border.now), border.x1(border.now) - eye.getX()};
        double[] speed = {-dir.getZ(), dir.getZ(), -dir.getX(), dir.getX()};
        int wall = -1;
        double reach = 5;
        for (int i = 0; i < 4; i++) {
            if (speed[i] > 1e-6 && gap[i] / speed[i] < reach) {
                reach = gap[i] / speed[i];
                wall = i;
            }
        }
        if (wall < 0) return;
        resendUntil.put(p.getUniqueId(), border.now + 6);
        // Not through blocks that are in the way.
        if (reach > 0.05 && p.getWorld().rayTraceBlocks(eye, dir, reach) != null) return;
        Location hit = eye.add(dir.multiply(reach));
        shock(p, wall, wall <= 1 ? hit.getX() : hit.getZ(), hit.getY(), 5);
    }

    private void forget(UUID id) {
        fakes.remove(id);
        resendUntil.remove(id);
        nextShock.remove(id);
        touching.remove(id);
    }

    // ---- players ----

    private void bringBack(Player p) {
        p.leaveVehicle();
        Location l = p.getLocation();
        l.setX(border.clampX(l.getX(), 1));
        l.setZ(border.clampZ(l.getZ(), 1));
        if (!l.getBlock().isPassable() || !l.clone().add(0, 1, 0).getBlock().isPassable()) {
            l.setY(l.getWorld().getHighestBlockYAt(l) + 1);
        }
        p.setFallDistance(0);
        p.teleport(l, PlayerTeleportEvent.TeleportCause.PLUGIN);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        if (e instanceof PlayerTeleportEvent || !held(e.getPlayer())) return;
        Location to = e.getTo();
        if (border.inside(to, HALF_WIDTH - 0.01)) return;
        // Already well outside (the border shrank): the once-a-second check brings them back.
        if (!border.inside(e.getFrom(), 0)) return;
        Location fixed = to.clone();
        fixed.setX(border.clampX(to.getX(), HALF_WIDTH));
        fixed.setZ(border.clampZ(to.getZ(), HALF_WIDTH));
        e.setTo(fixed);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        Player p = e.getPlayer();
        Location to = e.getTo();
        if (!border.active(to.getWorld()) || p.getGameMode() == GameMode.SPECTATOR
            || p.hasPermission("textborder.bypass") || border.inside(to, 0)) return;
        if (e.getCause() == PlayerTeleportEvent.TeleportCause.ENDER_PEARL
            || e.getCause() == PlayerTeleportEvent.TeleportCause.CONSUMABLE_EFFECT) {
            e.setCancelled(true);
            return;
        }
        // Commands and portals: land just inside instead. The regular check fixes the height.
        Location fixed = to.clone();
        fixed.setX(border.clampX(to.getX(), 1));
        fixed.setZ(border.clampZ(to.getZ(), 1));
        e.setTo(fixed);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (held(p) && !border.inside(p.getLocation(), 0)) bringBack(p);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { forget(e.getPlayer().getUniqueId()); }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent e) { fakes.remove(e.getPlayer().getUniqueId()); }

    // ---- vehicles and mobs ----

    @EventHandler
    public void onVehicle(VehicleMoveEvent e) {
        if (!border.active(e.getTo().getWorld())) return;
        double half = e.getVehicle().getWidth() / 2;
        if (border.inside(e.getTo(), half - 0.05) || !border.inside(e.getFrom(), 0)) return;
        boolean carriesPlayer = false;
        for (Entity r : e.getVehicle().getPassengers()) carriesPlayer |= r instanceof Player p && held(p);
        if (!carriesPlayer && !containMobs) return;
        Location back = e.getTo().clone();
        back.setX(border.clampX(back.getX(), half));
        back.setZ(border.clampZ(back.getZ(), half));
        e.getVehicle().setVelocity(new Vector());
        e.getVehicle().teleport(back);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMob(EntityMoveEvent e) {
        if (!containMobs || !e.hasChangedPosition() || !border.active(e.getTo().getWorld())) return;
        double half = Math.min(e.getEntity().getWidth() / 2, 1);
        if (border.inside(e.getTo(), half) || !border.inside(e.getFrom(), 0)) return;
        Location to = e.getTo().clone();
        to.setX(border.clampX(to.getX(), half));
        to.setZ(border.clampZ(to.getZ(), half));
        e.setTo(to);
    }

    // ---- blocks ----

    private boolean blocked(Player p, Block b) { return held(p) && !border.blockInside(b.getX(), b.getZ()); }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { if (blocked(e.getPlayer(), e.getBlock())) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) { if (blocked(e.getPlayer(), e.getBlock())) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void onFill(PlayerBucketFillEvent e) { if (blocked(e.getPlayer(), e.getBlock())) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void onEmpty(PlayerBucketEmptyEvent e) { if (blocked(e.getPlayer(), e.getBlock())) e.setCancelled(true); }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getClickedBlock() != null && blocked(e.getPlayer(), e.getClickedBlock())) {
            e.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent e) {
        if (border.active(e.getLocation().getWorld())) e.blockList().removeIf(b -> !border.blockInside(b.getX(), b.getZ()));
    }

    @EventHandler(ignoreCancelled = true)
    public void onExplode(BlockExplodeEvent e) {
        if (border.active(e.getBlock().getWorld())) e.blockList().removeIf(b -> !border.blockInside(b.getX(), b.getZ()));
    }
}
