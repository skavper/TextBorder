package dev.textborder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Draws the wall with text displays. Only the parts near players exist. */
final class WallRenderer {
    private static final int NORTH = 0, SOUTH = 1, WEST = 2, EAST = 3;
    private static final float[] YAW = {0f, 180f, -90f, 90f};
    private static final int SPAWNS_PER_UPDATE = 300;

    enum Look { EMPTY, FILLED, GROWING }

    private static final class Part {
        TextDisplay display;
        boolean square;
        int sent;                // last colour sent to players
        // Squares only: centre inside the panel, size, brightness, and when to change next.
        double x, y, size, glow, depth;
        boolean ready;
        long nextChange;
    }

    private static final class Cell {
        int wall, col, row;
        double anchor;
        double base;             // where the wall was when this was made; it slides from there
        final double[] jolt = new double[3];
        boolean shaking;
        boolean late;            // made while moving, still has to join in
        long born;
        double strength;         // 1 near players, fading to 0 at the top of the wall
        final List<Part> parts = new ArrayList<>();
    }

    private final TextBorderPlugin plugin;
    private final Border border;
    final Ripples ripples;
    private final Map<Long, Cell> cells = new HashMap<>();
    private final Map<UUID, TextDisplay> labels = new HashMap<>();
    private final int lowColor, highColor;
    private final double emptyOpacity, filledOpacity, gradientHeight, speed;
    private final double tile, range, fillHeight, labelRange;
    private final float labelScale;
    private final int maxDisplays;
    private int displays;

    double fillBottom;
    double shownFill;
    /** Set while growing: overrides the look of the whole wall. */
    Look override;

    WallRenderer(TextBorderPlugin plugin, Border border) {
        this.plugin = plugin;
        this.border = border;
        ripples = new Ripples(plugin, border);
        var c = plugin.getConfig();
        tile = Math.max(1, c.getDouble("tile-size", 4));
        range = Math.max(8, c.getDouble("render-distance", 72));
        fillHeight = Math.max(1, c.getDouble("fill-height", 48));
        labelRange = c.getDouble("label-distance", 24);
        labelScale = (float) c.getDouble("label-scale", 1.5);
        maxDisplays = c.getInt("max-displays", 6000);
        lowColor = rgb(c.getString("colors.bottom", "C80000"), 0xC80000);
        highColor = rgb(c.getString("colors.top", "FF7A66"), 0xFF7A66);
        emptyOpacity = Border.clamp(c.getDouble("colors.empty-opacity", 0.6), 0, 1);
        filledOpacity = Border.clamp(c.getDouble("colors.filled-opacity", 0.85), 0, 1);
        speed = Border.clamp(c.getDouble("animation-speed", 1), 0.1, 5);
        gradientHeight = Math.max(1, c.getDouble("colors.gradient-height", 56));
    }

    private int rgb(String hex, int fallback) {
        try {
            return Integer.parseInt(hex.replace("#", ""), 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            plugin.getLogger().warning("Bad colour '" + hex + "' in config.yml, using the default.");
            return fallback;
        }
    }

    int displayCount() { return displays; }

    void clear() {
        ripples.clear();
        for (Cell c : cells.values()) remove(c);
        cells.clear();
        labels.values().forEach(TextDisplay::remove);
        labels.clear();
        displays = 0;
    }

    void tick() {
        if (!border.enabled || border.world == null) {
            if (!cells.isEmpty() || !labels.isEmpty()) clear();
            return;
        }
        // Raise or lower the fill line smoothly.
        double diff = border.fill - shownFill;
        shownFill = Math.abs(diff) <= 2 ? border.fill : shownFill + Math.signum(diff) * 2;

        long now = border.now;
        boolean moving = border.moving();
        // One long, even slide that the player's own game draws, so it is smooth at any frame rate.
        if (border.moveStartsNow()) {
            for (Cell c : cells.values()) slide(c, now);
        }
        if (now % 5 == 0) updateCells(now);
        ripples.tick();
        recolor(now, moving);
        if (!moving && now % 2 == 0) shake();
        if (now % 2 == 0) updateLabels();
    }

    // ---- which tiles should exist ----

    private void updateCells(long now) {
        Map<Long, Double> wanted = new HashMap<>();
        double x0 = border.x0(now), x1 = border.x1(now), z0 = border.z0(now), z1 = border.z1(now);
        for (Player p : border.world.getPlayers()) {
            Location l = p.getLocation();
            want(wanted, NORTH, l.getX(), l.getZ() - z0, l.getY());
            want(wanted, SOUTH, l.getX(), z1 - l.getZ(), l.getY());
            want(wanted, WEST, l.getZ(), l.getX() - x0, l.getY());
            want(wanted, EAST, l.getZ(), x1 - l.getX(), l.getY());
        }
        for (Iterator<Cell> it = cells.values().iterator(); it.hasNext(); ) {
            Cell c = it.next();
            boolean broken = c.parts.isEmpty() || !c.parts.get(0).display.isValid();
            Double strength = wanted.get(key(c.wall, c.col, c.row));
            if (broken || strength == null) {
                remove(c);
                it.remove();
            } else {
                c.strength = strength;
            }
        }
        int budget = SPAWNS_PER_UPDATE;
        for (long k : wanted.keySet()) {
            if (budget <= 0 || displays >= maxDisplays) break;
            if (cells.containsKey(k)) continue;
            Cell c = spawn(k, now, wanted.get(k));
            if (c != null) {
                cells.put(k, c);
                budget -= c.parts.size();
            }
        }
    }

    private void want(Map<Long, Double> out, int wall, double along, double dist, double y) {
        if (Math.abs(dist) >= range) return;
        double half = Math.sqrt(range * range - dist * dist);
        double mid = center(wall);
        double from = border.finalSpot(wall <= SOUTH, along - half, border.now);
        double to = border.finalSpot(wall <= SOUTH, along + half, border.now);
        int c0 = (int) Math.floor((from - mid) / tile);
        int c1 = (int) Math.ceil((to - mid) / tile) - 1;
        int r0 = (int) Math.floor((y - 16) / tile), r1 = (int) Math.floor((y + 44) / tile);
        for (int r = r0; r <= r1; r++) {
            // The top melts into the sky.
            double strength = Border.clamp(1 - (r * tile - y - 14) / 30, 0, 1);
            if (strength < 0.12) continue;
            for (int c = c0; c <= c1; c++) out.merge(key(wall, c, r), strength, Math::max);
        }
    }

    private double center(int wall) {
        return Math.floor(wall <= SOUTH ? border.centerX : border.centerZ);
    }

    // ---- making tiles ----

    private Cell spawn(long key, long now, double strength) {
        Cell c = new Cell();
        c.wall = (int) (key >>> 62) & 3;
        c.col = (int) ((key >>> 31) & 0x7FFFFFFFL) - (1 << 30);
        c.row = (int) (key & 0x7FFFFFFFL) - (1 << 30);
        c.anchor = center(c.wall) + (c.col + 0.5) * tile;
        c.born = now;
        c.base = edge(c.wall, now);
        Location at = location(c, now);
        if (!at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) return null;

        c.strength = strength;
        // One seamless panel, with one or two squares living on it.
        c.parts.add(new Part());
        int squares = Math.random() < 0.35 ? 2 : 1;
        for (int i = 0; i < squares; i++) {
            Part q = new Part();
            q.square = true;
            q.depth = 0.03 + Math.random() * 0.06;   // overlapping squares must not flicker
            scatter(q);
            // Most are already there, so a new wall does not start out empty.
            if (Math.random() < 0.65) q.size = randomSize();
            q.nextChange = now + 10 + (long) (Math.random() * 100);
            c.parts.add(q);
        }
        boolean moving = border.moving();
        c.late = moving;
        double reach = tile + 2 * (now < border.moveEnd() ? border.travel() : 0);
        for (Part p : c.parts) {
            p.display = border.world.spawn(at, TextDisplay.class, d -> {
                d.setPersistent(false);
                d.text(Component.text(" "));
                d.setBillboard(Display.Billboard.FIXED);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setShadowed(false);
                d.setViewRange(4f);
                // Real size, or clients that hide covered entities hide tiles that start in the ground.
                d.setDisplayWidth((float) reach);
                d.setDisplayHeight((float) tile);
                // New tiles fade in, except on a moving wall, where every colour is held.
                int color = color(c, p);
                p.sent = moving ? color : color & 0xFFFFFF | 0x1A000000;
                d.setBackgroundColor(Color.fromARGB(p.sent));
                shape(d, c, p, moving ? now + 2 : now);
            });
            displays++;
        }
        return c;
    }

    private void remove(Cell c) {
        for (Part p : c.parts) {
            if (p.display != null) p.display.remove();
            displays--;
        }
    }

    private Location location(Cell c, long t) {
        double y = c.row * tile;
        return switch (c.wall) {
            case NORTH -> new Location(border.world, c.anchor, y, border.z0(t), YAW[NORTH], 0);
            case SOUTH -> new Location(border.world, c.anchor, y, border.z1(t), YAW[SOUTH], 0);
            case WEST -> new Location(border.world, border.x0(t), y, c.anchor, YAW[WEST], 0);
            default -> new Location(border.world, border.x1(t), y, c.anchor, YAW[EAST], 0);
        };
    }

    private double edge(int wall, long t) {
        return switch (wall) {
            case NORTH -> border.z0(t);
            case SOUTH -> border.z1(t);
            case WEST -> border.x0(t);
            default -> border.x1(t);
        };
    }

    private void shake() {
        if (!ripples.busy()) return;
        for (Cell c : cells.values()) {
            ripples.jolt(c.wall, c.anchor, (c.row + 0.5) * tile, c.jolt);
            boolean moved = c.jolt[0] != 0 || c.jolt[1] != 0 || c.jolt[2] != 0;
            if (!moved && !c.shaking) continue;
            c.shaking = moved;
            for (Part p : c.parts) {
                p.display.setInterpolationDuration(2);
                p.display.setInterpolationDelay(0);
                shape(p.display, c, p, border.now);
            }
        }
    }

    private static void still(Cell c) {
        c.shaking = false;
        java.util.Arrays.fill(c.jolt, 0);
    }

    /** Starts the slide to where the wall ends up, or joins in with the rest of it. */
    private void slide(Cell c, long now) {
        c.late = false;
        still(c);
        int ticks = (int) Math.max(1, border.moveEnd() - now);
        for (Part p : c.parts) {
            // Covers the whole trip, so clients do not hide the tile on the way.
            p.display.setDisplayWidth((float) (tile + 2 * (border.travel() + Math.abs(edge(c.wall, now) - c.base))));
            p.display.setInterpolationDuration(ticks);
            p.display.setInterpolationDelay(0);
            shape(p.display, c, p, border.moveEnd());
        }
    }

    /** Freezes every tile where it is now, when a new move replaces one that is still going. */
    void hold() {
        for (Cell c : cells.values()) {
            still(c);
            for (Part p : c.parts) {
                p.display.setInterpolationDuration(1);
                p.display.setInterpolationDelay(0);
                shape(p.display, c, p, border.now);
            }
        }
    }

    /**
     * A text display holding one space draws a plain rectangle: scale 8 x 4 makes it exactly
     * 1 x 1 block. Everything is cut off cleanly at the corners.
     */
    private void shape(TextDisplay d, Cell c, Part p, long t) {
        boolean alongX = c.wall <= SOUTH;
        double start = c.anchor - tile / 2;
        // Squares stay inside their own panel: one that crossed into the next would hide its red.
        double half = p.size / 2, x = Border.clamp(p.x, half, tile - half), y = Border.clamp(p.y, half, tile - half);
        double from = p.square ? start + x - half : start;
        double to = p.square ? start + x + half : start + tile;
        double a = border.spot(alongX, from, t) - c.anchor;
        double b = border.spot(alongX, to, t) - c.anchor;
        // On these two walls the display's own right-hand side points the other way.
        boolean flipped = c.wall == SOUTH || c.wall == WEST;
        double left = flipped ? -b : a;
        // The display itself never moves. Sliding it like this is what keeps the motion smooth.
        double out = edge(c.wall, t) - c.base;
        if (c.wall == SOUTH || c.wall == EAST) out = -out;
        float w = (float) Math.max(0.0001, b - a), h = (float) (p.square ? Math.max(0.0001, p.size) : tile);
        d.setTransformation(new Transformation(
            new Vector3f((float) (left + c.jolt[0]) + 0.4f * w, (float) (c.jolt[1] + (p.square ? y - half : 0)), (float) (c.jolt[2] + out + (p.square ? p.depth : 0.01))),
            new Quaternionf(), new Vector3f(8 * w, 4 * h, 1), new Quaternionf()));
    }

    // ---- squares that grow, shrink and move around ----

    private double randomSize() {
        double u = Math.random();
        // Mostly small and medium, with a few that nearly fill the panel.
        return tile * (u < 0.12 ? 0.8 + Math.random() * 0.2 : 0.12 + 0.58 * Math.random());
    }

    private void scatter(Part p) {
        p.x = Math.random() * tile;
        p.y = Math.random() * tile;
        p.glow = Math.random() < 0.2 ? 0.45 : 0.08 + Math.random() * 0.2;
    }

    /** Next step in a square's life. */
    private void change(Cell c, Part p, long now) {
        int ticks;
        if (p.size <= 0 && !p.ready) {
            // Jump to a new spot while invisible, then grow there a moment later.
            scatter(p);
            p.ready = true;
            p.nextChange = now + 4;
            ticks = 0;
        } else {
            p.ready = false;
            boolean vanish = p.size > 0 && Math.random() < 0.5;
            p.size = vanish ? 0 : randomSize();
            ticks = (int) ((15 + Math.random() * 35) / speed);
            // Everything gets restless while the border is growing.
            double rest = (vanish ? 5 : 20 + Math.random() * 80) / (override != null ? 3 : 1);
            p.nextChange = now + ticks + (long) (rest / speed);
        }
        p.sent = color(c, p);
        p.display.setInterpolationDuration(ticks);
        p.display.setInterpolationDelay(0);
        p.display.setBackgroundColor(Color.fromARGB(p.sent));
        shape(p.display, c, p, now);
    }

    // ---- colours ----

    private Look lookOf(Cell c) {
        if (override != null) return override;
        double middle = (c.row + 0.5) * tile;
        return shownFill > 0 && middle < fillBottom + fillHeight * shownFill / 100 ? Look.FILLED : Look.EMPTY;
    }

    /** Deep red at the bottom, lighter and thinner the higher it goes. */
    private int color(Cell c, Part p) {
        Look look = lookOf(c);
        double height = Border.clamp(((c.row + 0.5) * tile - fillBottom) / gradientHeight, 0, 1);
        int rgb = mixColors(lowColor, highColor, height);
        double opacity = (look == Look.EMPTY ? emptyOpacity : filledOpacity) * (1 - 0.3 * height);
        double white = look == Look.GROWING ? 0.2 : 0;
        if (!p.square && ripples.busy()) white += 0.3 * ripples.flash(c.wall, c.anchor, (c.row + 0.5) * tile);
        if (p.square) {
            white += p.glow;
            opacity = Math.min(1, opacity * 1.3);
        }
        int alpha = (int) Math.round(255 * opacity * c.strength);
        return alpha << 24 | mixColors(rgb, 0xFFFFFF, Math.min(1, white));
    }

    private static int mixColors(int a, int b, double t) {
        int out = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            int x = a >> shift & 255, y = b >> shift & 255;
            out |= (int) Math.round(x + (y - x) * t) << shift;
        }
        return out;
    }

    private void recolor(long now, boolean moving) {
        // Moving and recolouring share one client animation, so colours wait for the wall to stop.
        if (moving) {
            for (Cell c : cells.values()) if (c.late && now - c.born >= 2) slide(c, now);
            return;
        }
        if (now % 2 != 0) return;
        for (Cell c : cells.values()) {
            if (now - c.born < 2) continue;
            for (Part p : c.parts) {
                if (p.square && now >= p.nextChange) {
                    change(c, p, now);
                    continue;
                }
                int color = color(c, p);
                if (color == p.sent) continue;
                p.sent = color;
                p.display.setInterpolationDuration(!p.square && ripples.busy() ? 2 : 15);
                p.display.setInterpolationDelay(0);
                p.display.setBackgroundColor(Color.fromARGB(color));
            }
        }
    }

    // ---- the "goal, 80%" text ----

    private void updateLabels() {
        Set<UUID> keep = new HashSet<>();
        int percent = override != null ? 100 : (int) Math.round(shownFill);
        if (percent > 0) {
            for (Player p : border.world.getPlayers()) {
                Location at = labelSpot(p);
                if (at == null) continue;
                keep.add(p.getUniqueId());
                String text = border.goal.isBlank() ? percent + "%" : border.goal + ", " + percent + "%";
                TextDisplay d = labels.get(p.getUniqueId());
                // Turning a corner: start fresh instead of spinning across the room.
                if (d != null && (!d.isValid() || d.getYaw() != at.getYaw())) {
                    d.remove();
                    d = null;
                }
                if (d == null) {
                    d = border.world.spawn(at, TextDisplay.class, n -> {
                        n.setPersistent(false);
                        n.setVisibleByDefault(false);
                        n.setBillboard(Display.Billboard.FIXED);
                        n.setBrightness(new Display.Brightness(15, 15));
                        n.setShadowed(true);
                        n.setLineWidth(400);
                        n.setBackgroundColor(Color.fromARGB(0));
                        n.setTeleportDuration(3);
                        n.setDisplayWidth(8);
                        n.setDisplayHeight(2);
                    });
                    p.showEntity(plugin, d);
                    labels.put(p.getUniqueId(), d);
                } else {
                    d.teleport(at);
                }
                d.text(Component.text(text, NamedTextColor.WHITE));
                // Smaller up close, so it stays readable when you stand at the wall.
                float scale = (float) Border.clamp(p.getEyeLocation().distance(at) / 6, 0.06, labelScale);
                if (Math.abs(d.getTransformation().getScale().x - scale) > 0.01) {
                    d.setInterpolationDuration(3);
                    d.setInterpolationDelay(0);
                    d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(),
                        new Vector3f(scale), new Quaternionf()));
                }
            }
        }
        labels.entrySet().removeIf(e -> {
            if (keep.contains(e.getKey())) return false;
            e.getValue().remove();
            return true;
        });
    }

    private Location labelSpot(Player p) {
        if (p.getGameMode() == GameMode.SPECTATOR) return null;
        Location l = p.getEyeLocation();
        double x0 = border.x0(border.now), x1 = border.x1(border.now);
        double z0 = border.z0(border.now), z1 = border.z1(border.now);
        double[] dist = {l.getZ() - z0, z1 - l.getZ(), l.getX() - x0, x1 - l.getX()};
        int wall = 0;
        for (int i = 1; i < 4; i++) if (dist[i] < dist[wall]) wall = i;
        if (dist[wall] < 0 || dist[wall] > labelRange) return null;
        double x = Border.clamp(l.getX(), x0 + 3, x1 - 3), z = Border.clamp(l.getZ(), z0 + 3, z1 - 3);
        double off = 0.1;
        return switch (wall) {
            case NORTH -> new Location(l.getWorld(), x, l.getY(), z0 + off, YAW[wall], 0);
            case SOUTH -> new Location(l.getWorld(), x, l.getY(), z1 - off, YAW[wall], 0);
            case WEST -> new Location(l.getWorld(), x0 + off, l.getY(), z, YAW[wall], 0);
            default -> new Location(l.getWorld(), x1 - off, l.getY(), z, YAW[wall], 0);
        };
    }

    // ---- small helpers ----

    private static long key(int wall, int col, int row) {
        return (long) wall << 62 | (long) (col + (1 << 30)) << 31 | (row + (1 << 30));
    }
}
