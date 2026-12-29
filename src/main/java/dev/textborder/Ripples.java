package dev.textborder;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The electric shock where someone touches the wall. Everything is square and sits on a pixel grid:
 * a blocky wave of pixels pops outwards while stair-stepped lightning flickers in the middle.
 */
final class Ripples {
    private static final int MAX_ACTIVE = 12;
    private static final int LIFE = 26;
    private static final int SHAKE_TIME = 14;
    private static final double SHAKE_RANGE = 12;
    /** Size of a pixel in the wave and in the lightning, in blocks. */
    private static final double PIXEL = 0.5, BOLT = 0.125;
    private static final int RADIUS = 8;            // in wave pixels
    private static final double TICKS_PER_PIXEL = 1.5;
    private static final int BOLTS = 4, BOLT_PIECES = 6;
    private static final int[] HOT = {0xFFFFFFFF, 0xFFFFD9D2, 0xFFFF8C7A, 0xF0FF4A3A};

    private record Spark(TextDisplay display, double x, double y, double size, long born) {}

    private final class Ripple {
        final int wall;
        final double along, y;
        final Location at;
        final long start;
        /** How far the wall goes to each side of the centre, as the display sees it. */
        final double left, right;
        /** Pixels still to come, as {x, y, ticks to wait}. */
        final List<int[]> waiting = new ArrayList<>();
        final List<Spark> sparks = new ArrayList<>();
        final List<TextDisplay> bolts = new ArrayList<>();
        /** Which way the wall is jolting right now: sideways, up, in or out. */
        double joltX, joltY, joltZ;

        Ripple(int wall, double along, double y) {
            this.wall = wall;
            // Snap to the pixel grid.
            this.along = along = Math.floor(along / PIXEL) * PIXEL + PIXEL / 2;
            this.y = y = Math.floor(y / PIXEL) * PIXEL + PIXEL / 2;
            long now = border.now;
            start = now + 1;   // drawn from the next tick on
            double lo = wall <= 1 ? border.x0(now) : border.z0(now), hi = wall <= 1 ? border.x1(now) : border.z1(now);
            boolean flipped = wall == 1 || wall == 2;
            left = flipped ? along - hi : lo - along;
            right = flipped ? along - lo : hi - along;
            at = switch (wall) {
                case 0 -> new Location(border.world, along, y, border.z0(now), 0, 0);
                case 1 -> new Location(border.world, along, y, border.z1(now), 180, 0);
                case 2 -> new Location(border.world, border.x0(now), y, along, -90, 0);
                default -> new Location(border.world, border.x1(now), y, along, 90, 0);
            };
            for (int px = -RADIUS; px <= RADIUS; px++) {
                for (int py = -RADIUS; py <= RADIUS; py++) {
                    double away = Math.hypot(px, py);
                    // Fewer pixels further out, so the wave breaks up as it spreads.
                    if (away > RADIUS || Math.random() > 0.6 - 0.45 * away / RADIUS) continue;
                    if ((px - 0.5) * PIXEL < left || (px + 0.5) * PIXEL > right) continue;
                    waiting.add(new int[] {px, py, (int) (away * TICKS_PER_PIXEL)});
                }
            }
        }

        /** Returns false when it is over. */
        boolean tick() {
            int age = (int) (border.now - start);
            if (age % 2 == 0) {
                double left = Math.max(0, 1 - age / (double) SHAKE_TIME);
                joltX = swing(0.3 * left);
                joltY = swing(0.2 * left);
                joltZ = swing(0.3 * left);
            }
            for (Iterator<int[]> it = waiting.iterator(); it.hasNext(); ) {
                int[] w = it.next();
                if (w[2] > age) continue;
                it.remove();
                int heat = Math.min(HOT.length - 1, (int) (Math.hypot(w[0], w[1]) / RADIUS * HOT.length));
                double x = w[0] * PIXEL, h = w[1] * PIXEL;
                TextDisplay d = piece(at, HOT[heat]);
                box(d, x - PIXEL / 2, h - PIXEL / 2, PIXEL, PIXEL, 0.11);
                sparks.add(new Spark(d, x, h, PIXEL, border.now));
            }
            for (Iterator<Spark> it = sparks.iterator(); it.hasNext(); ) {
                Spark s = it.next();
                long old = border.now - s.born;
                if (old == 2) {
                    s.display.setInterpolationDuration(5);
                    s.display.setInterpolationDelay(0);
                    box(s.display, s.x, s.y, 0.0001, 0.0001, 0.11);
                } else if (old >= 8) {
                    s.display.remove();
                    it.remove();
                }
            }
            if (age == 0) for (int i = 0; i < BOLTS * BOLT_PIECES; i++) bolts.add(piece(at, HOT[i % 2]));
            if (age == 0 || age == 3 || age == 6 || age == 9) crackle();
            if (age == 12) {
                bolts.forEach(TextDisplay::remove);
                bolts.clear();
            }
            return age < LIFE;
        }

        /** New stair-stepped bolts, one towards each side, changed a few times so they flicker. */
        void crackle() {
            for (int b = 0; b < BOLTS; b++) {
                boolean sideways = b < 2;
                int way = b % 2 == 0 ? 1 : -1;
                double x = 0, h = 0;
                for (int i = 0; i < BOLT_PIECES; i++) {
                    // Long steps outwards, short ones across.
                    boolean outwards = i % 2 == 0;
                    double length = BOLT * (outwards ? 3 + (int) (Math.random() * 5) : 2 + (int) (Math.random() * 4));
                    double move = outwards ? way * length : Math.random() < 0.5 ? length : -length;
                    double nx = sideways == outwards ? x + move : x, nh = sideways == outwards ? h : h + move;
                    TextDisplay d = bolts.get(b * BOLT_PIECES + i);
                    d.setInterpolationDuration(0);
                    d.setInterpolationDelay(0);
                    double from = Math.max(left, Math.min(x, nx) - BOLT / 2), to = Math.min(right, Math.max(x, nx) + BOLT / 2);
                    box(d, from, Math.min(h, nh) - BOLT / 2, Math.max(0.0001, to - from), Math.abs(nh - h) + BOLT, 0.13);
                    x = nx;
                    h = nh;
                }
            }
        }

        void end() {
            sparks.forEach(s -> s.display.remove());
            sparks.clear();
            bolts.forEach(TextDisplay::remove);
            bolts.clear();
        }
    }

    private final Border border;
    private final boolean enabled, sound;
    private final List<Ripple> active = new ArrayList<>();

    Ripples(TextBorderPlugin plugin, Border border) {
        this.border = border;
        enabled = plugin.getConfig().getBoolean("ripple", true);
        sound = plugin.getConfig().getBoolean("ripple-sound", true);
    }

    /** Walls: 0 north, 1 south, 2 west, 3 east. */
    void start(int wall, double along, double y) {
        if (!enabled || !border.enabled || border.moving() || active.size() >= MAX_ACTIVE) return;
        Ripple r = new Ripple(wall, along, y);
        active.add(r);
        border.world.spawnParticle(Particle.ELECTRIC_SPARK, r.at, 10, 0.3, 0.3, 0.3, 0.05);
        if (sound) {
            border.world.playSound(r.at, "minecraft:entity.lightning_bolt.impact", SoundCategory.BLOCKS, 0.12f,
                1.7f + (float) Math.random() * 0.3f);
        }
    }

    void tick() {
        for (Iterator<Ripple> it = active.iterator(); it.hasNext(); ) {
            Ripple r = it.next();
            if (!border.moving() && r.tick()) continue;
            r.end();
            it.remove();
        }
    }

    boolean busy() { return !active.isEmpty(); }

    /** How much a panel lights up right now as the shock passes it, 0 to 1. */
    double flash(int wall, double along, double y) {
        double most = 0;
        for (Ripple r : active) {
            if (r.wall != wall) continue;
            double age = border.now - r.start;
            double away = Math.abs(Math.hypot(along - r.along, y - r.y) - age * PIXEL / TICKS_PER_PIXEL);
            if (away < 3) most = Math.max(most, (1 - away / 3) * (1 - age / LIFE));
        }
        return most;
    }

    /** Hard left or hard right, never a lazy middle, so it reads as a shake. */
    private static double swing(double size) {
        return (Math.random() < 0.5 ? -1 : 1) * size * (0.5 + Math.random() * 0.5);
    }

    /** Adds up how far a panel is knocked out of place. Neighbours move together, so no gaps show. */
    void jolt(int wall, double along, double y, double[] out) {
        out[0] = out[1] = out[2] = 0;
        for (Ripple r : active) {
            if (r.wall != wall) continue;
            double near = 1 - Math.hypot(along - r.along, y - r.y) / SHAKE_RANGE;
            if (near <= 0) continue;
            out[0] += r.joltX * near;
            out[1] += r.joltY * near;
            out[2] += r.joltZ * near;
        }
        for (int i = 0; i < 3; i++) out[i] = Border.clamp(out[i], -0.4, 0.4);
    }

    void clear() {
        active.forEach(Ripple::end);
        active.clear();
    }

    /** Turns a display into an upright rectangle, measured from its bottom left corner. */
    private static void box(TextDisplay d, double x, double y, double w, double h, double depth) {
        d.setTransformation(new Transformation(new Vector3f((float) (x + 0.4 * w), (float) y, (float) depth),
            new Quaternionf(), new Vector3f((float) (8 * w), (float) (4 * h), 1), new Quaternionf()));
    }

    private TextDisplay piece(Location at, int color) {
        return border.world.spawn(at, TextDisplay.class, d -> {
            d.setPersistent(false);
            d.text(Component.text(" "));
            d.setBillboard(Display.Billboard.FIXED);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setViewRange(2f);
            d.setDisplayWidth(10);
            d.setDisplayHeight(5);
            d.setBackgroundColor(Color.fromARGB(color));
            box(d, 0, 0, 0.0001, 0.0001, 0.11);
        });
    }
}
