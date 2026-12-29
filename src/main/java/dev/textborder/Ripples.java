package dev.textborder;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Display;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** The electric shock where someone touches the wall: rings spread out and small bolts crackle. */
final class Ripples {
    private static final int MAX_ACTIVE = 16;
    private static final int LIFE = 26;
    private static final int RING_PIECES = 24, RING_TIME = 14;
    private static final double RING_RADIUS = 5;
    private static final int BOLTS = 5, BOLT_PIECES = 5;
    private static final int RING_COLOR = 0xE0FFB4A8, BOLT_COLOR = 0xF0FFF0EC;

    private final class Ripple {
        final int wall;
        final double along, y;
        final Location at;
        final long start;
        /** How far the wall goes to each side of the centre, as the display sees it. */
        final double left, right;
        final List<TextDisplay> firstRing = new ArrayList<>(), secondRing = new ArrayList<>(), bolts = new ArrayList<>();

        Ripple(int wall, double along, double y) {
            this.wall = wall;
            this.along = along;
            this.y = y;
            start = border.now + 1;   // drawn from the next tick on
            double lo = wall <= 1 ? border.x0(start) : border.z0(start);
            double hi = wall <= 1 ? border.x1(start) : border.z1(start);
            boolean flipped = wall == 1 || wall == 2;
            left = flipped ? along - hi : lo - along;
            right = flipped ? along - lo : hi - along;
            at = switch (wall) {
                case 0 -> new Location(border.world, along, y, border.z0(start), 0, 0);
                case 1 -> new Location(border.world, along, y, border.z1(start), 180, 0);
                case 2 -> new Location(border.world, border.x0(start), y, along, -90, 0);
                default -> new Location(border.world, border.x1(start), y, along, 90, 0);
            };
        }

        /** Returns false when it is over. */
        boolean tick() {
            int age = (int) (border.now - start);
            if (age == 0) {
                ring(firstRing);
                for (int i = 0; i < BOLTS * BOLT_PIECES; i++) bolts.add(piece(at, BOLT_COLOR));
                crackle();
            }
            if (age == 2) spread(firstRing);
            if (age == 5) ring(secondRing);
            if (age == 7) spread(secondRing);
            if (age == 3 || age == 6 || age == 9) crackle();
            if (age == 12) clear(bolts);
            if (age == 2 + RING_TIME) clear(firstRing);
            if (age == 7 + RING_TIME) clear(secondRing);
            return age < LIFE;
        }

        void ring(List<TextDisplay> ring) {
            for (int i = 0; i < RING_PIECES; i++) {
                TextDisplay d = piece(at, RING_COLOR);
                ringPiece(d, i, 0.25, 0.1);
                ring.add(d);
            }
        }

        void spread(List<TextDisplay> ring) {
            for (int i = 0; i < ring.size(); i++) {
                TextDisplay d = ring.get(i);
                d.setInterpolationDuration(RING_TIME);
                d.setInterpolationDelay(0);
                d.setBackgroundColor(Color.fromARGB(RING_COLOR & 0xFFFFFF | 0x10000000));
                ringPiece(d, i, RING_RADIUS, 0.16);
            }
        }

        void ringPiece(TextDisplay d, int i, double radius, double thick) {
            double a = i * 2 * Math.PI / RING_PIECES, b = (i + 1) * 2 * Math.PI / RING_PIECES;
            line(d, radius * Math.cos(a), radius * Math.sin(a), radius * Math.cos(b), radius * Math.sin(b), thick);
        }

        /** Draws a new set of jagged bolts, so they flicker like electricity. */
        void crackle() {
            for (int b = 0; b < BOLTS; b++) {
                double angle = (b + Math.random()) * 2 * Math.PI / BOLTS;
                double x = 0, h = 0;
                for (int i = 0; i < BOLT_PIECES; i++) {
                    double turn = angle + (Math.random() - 0.5) * 1.8, length = 0.3 + Math.random() * 0.6;
                    double nx = x + length * Math.cos(turn), nh = h + length * Math.sin(turn);
                    TextDisplay d = bolts.get(b * BOLT_PIECES + i);
                    d.setInterpolationDuration(0);
                    d.setInterpolationDelay(0);
                    line(d, x, h, nx, nh, 0.08 - 0.012 * i);
                    x = nx;
                    h = nh;
                }
            }
        }

        /** Stretches a display into a line on the wall, kept inside the corners. */
        void line(TextDisplay d, double ax, double ay, double bx, double by, double thick) {
            ax = Border.clamp(ax, left, right);
            bx = Border.clamp(bx, left, right);
            float length = (float) Math.max(0.0001, Math.hypot(bx - ax, by - ay));
            float t = (float) thick;
            Quaternionf turn = new Quaternionf().rotationZ((float) Math.atan2(by - ay, bx - ax));
            Vector3f move = turn.transform(new Vector3f(0.4f * length, -t / 2, 0)).add((float) ax, (float) ay, 0.12f);
            d.setTransformation(new Transformation(move, turn, new Vector3f(8 * length, 4 * t, 1), new Quaternionf()));
        }

        void end() {
            clear(firstRing);
            clear(secondRing);
            clear(bolts);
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
        if (!enabled || !border.enabled || active.size() >= MAX_ACTIVE) return;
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
            if (r.tick()) continue;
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
            double away = Math.abs(Math.hypot(along - r.along, y - r.y) - age * 0.5);
            if (away < 3) most = Math.max(most, (1 - away / 3) * (1 - age / LIFE));
        }
        return most;
    }

    void clear() {
        active.forEach(Ripple::end);
        active.clear();
    }

    private static void clear(List<TextDisplay> list) {
        list.forEach(TextDisplay::remove);
        list.clear();
    }

    private TextDisplay piece(Location at, int color) {
        return border.world.spawn(at, TextDisplay.class, d -> {
            d.setPersistent(false);
            d.text(net.kyori.adventure.text.Component.text(" "));
            d.setBillboard(Display.Billboard.FIXED);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setViewRange(2f);
            d.setDisplayWidth(12);
            d.setDisplayHeight(12);
            d.setBackgroundColor(Color.fromARGB(color));
            d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(0.0001f), new Quaternionf()));
        });
    }
}
