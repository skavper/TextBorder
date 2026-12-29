package dev.textborder;

import org.bukkit.Location;
import org.bukkit.World;

/** Where the border is right now, and where it is heading. */
public final class Border {
    World world;
    double centerX, centerZ;
    int size = 130;
    boolean enabled;
    /** Fill in percent, plus the goal text shown on the wall. */
    int fill;
    String goal = "";

    private double fromX0, fromX1, fromZ0, fromZ1;
    private double toX0, toX1, toZ0, toZ1;
    private long moveStart, moveEnd;

    /** Current time in ticks, advanced by the plugin. */
    long now;

    void snapTo(int newSize) {
        size = newSize;
        computeTarget();
        fromX0 = toX0; fromX1 = toX1; fromZ0 = toZ0; fromZ1 = toZ1;
        moveStart = moveEnd = now;
    }

    void moveTo(int newSize, long delay, long duration) {
        double x0 = x0(now), x1 = x1(now), z0 = z0(now), z1 = z1(now);
        size = newSize;
        computeTarget();
        fromX0 = x0; fromX1 = x1; fromZ0 = z0; fromZ1 = z1;
        moveStart = now + delay;
        moveEnd = moveStart + Math.max(1, duration);
    }

    /** Edges always land on whole blocks, for odd sizes too. */
    private void computeTarget() {
        toX0 = Math.floor(centerX - size / 2.0);
        toX1 = toX0 + size;
        toZ0 = Math.floor(centerZ - size / 2.0);
        toZ1 = toZ0 + size;
    }

    private double lerp(double a, double b, long t) {
        if (t >= moveEnd) return b;
        if (t <= moveStart) return a;
        return a + (b - a) * (t - moveStart) / (double) (moveEnd - moveStart);
    }

    double x0(long t) { return lerp(fromX0, toX0, t); }
    double x1(long t) { return lerp(fromX1, toX1, t); }
    double z0(long t) { return lerp(fromZ0, toZ0, t); }
    double z1(long t) { return lerp(fromZ1, toZ1, t); }

    boolean moving() { return now >= moveStart && now < moveEnd; }
    long moveEnd() { return moveEnd; }

    // Solid limits, on whole blocks, so a block is either fully in or fully out.
    int minX() { return (int) Math.floor(x0(now) + 1e-6); }
    int maxX() { return (int) Math.ceil(x1(now) - 1e-6); }
    int minZ() { return (int) Math.floor(z0(now) + 1e-6); }
    int maxZ() { return (int) Math.ceil(z1(now) - 1e-6); }

    boolean active(World w) { return enabled && world != null && world.equals(w); }

    boolean blockInside(int x, int z) {
        return x >= minX() && x < maxX() && z >= minZ() && z < maxZ();
    }

    boolean inside(Location l, double margin) {
        return l.getX() >= minX() + margin && l.getX() <= maxX() - margin
            && l.getZ() >= minZ() + margin && l.getZ() <= maxZ() - margin;
    }

    double clampX(double x, double margin) { return clamp(x, minX() + margin, maxX() - margin); }
    double clampZ(double z, double margin) { return clamp(z, minZ() + margin, maxZ() - margin); }

    static double clamp(double v, double lo, double hi) {
        return lo > hi ? (lo + hi) / 2 : Math.max(lo, Math.min(hi, v));
    }
}
