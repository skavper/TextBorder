package dev.textborder;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class TextBorderPlugin extends JavaPlugin {
    private static final int MIN = 2, MAX = 100_000;

    private final Border border = new Border();
    private WallRenderer renderer;
    private BorderGuard guard;
    private File dataFile;
    /** 0 = not growing, otherwise the tick when the growing colours end. */
    private long growEnds, brightAt;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        dataFile = new File(getDataFolder(), "border.yml");
        renderer = new WallRenderer(this, border);
        guard = new BorderGuard(this, border, renderer.ripples);
        load();
        getServer().getPluginManager().registerEvents(guard, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1, 1);
    }

    @Override
    public void onDisable() {
        if (renderer != null) renderer.clear();
        if (guard != null) guard.clearBarriers();
    }

    private void tick() {
        border.now++;
        if (growEnds > 0) {
            if (border.now == brightAt) renderer.override = WallRenderer.Look.GROWING;
            if (border.now >= growEnds) {
                growEnds = 0;
                renderer.override = null;
                renderer.shownFill = border.fill;
            }
        }
        renderer.tick();
        guard.tick();
    }

    // ---- things other plugins can call too ----

    /** Jump straight to a size. */
    public void setBorder(int size) {
        cancelGrow();
        if (border.world == null) center(Bukkit.getWorlds().get(0).getSpawnLocation());
        border.enabled = true;
        border.snapTo(size);
        renderer.clear();
        save();
    }

    /** Fill to 100%, push the wall out, then start again from empty. Returns the new size. */
    public int growBorder(int blocks) {
        cancelGrow();
        int size = Math.min(MAX, border.size + blocks);
        long ticks = Math.max(20, (long) ((size - border.size) / 2.0 * getConfig().getInt("grow-ticks-per-block", 5) * 1.5));
        boolean interrupts = border.moving();
        border.moveTo(size, 40, ticks);
        if (interrupts) renderer.hold();
        renderer.override = WallRenderer.Look.FILLED;
        brightAt = border.now + 16;
        growEnds = border.moveEnd() + 50;
        border.fill = 0;
        border.goal = "";
        Title title = Title.title(Component.text("The border is growing", NamedTextColor.RED),
            Component.text(size + " × " + size, NamedTextColor.WHITE),
            Title.Times.times(Duration.ofMillis(500), Duration.ofMillis(3500), Duration.ofMillis(1000)));
        Bukkit.getScheduler().runTaskLater(this, () -> {
            for (Player p : border.world.getPlayers()) p.showTitle(title);
        }, 30);
        save();
        return size;
    }

    /** Show progress on the wall, 0 to 100, with an optional goal text. */
    public void fillBorder(int percent, String goal) {
        border.fill = Math.max(0, Math.min(100, percent));
        border.goal = goal == null ? "" : goal;
        save();
    }

    private void cancelGrow() {
        growEnds = 0;
        renderer.override = null;
    }

    private void center(Location l) {
        border.world = l.getWorld();
        border.centerX = l.getBlockX();
        border.centerZ = l.getBlockZ();
        renderer.fillBottom = l.getWorld().getHighestBlockYAt(l) + 1 + getConfig().getInt("fill-bottom-offset", -8);
    }

    // ---- saving ----

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("enabled", border.enabled);
        if (border.world != null) y.set("world", border.world.getName());
        y.set("center-x", border.centerX);
        y.set("center-z", border.centerZ);
        y.set("size", border.size);
        y.set("fill", border.fill);
        y.set("fill-bottom", renderer.fillBottom);
        y.set("goal", border.goal);
        try {
            y.save(dataFile);
        } catch (IOException e) {
            getLogger().warning("Could not save the border: " + e.getMessage());
        }
    }

    private void load() {
        if (!dataFile.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        World w = Bukkit.getWorld(y.getString("world", ""));
        if (w == null) {
            getLogger().warning("The border's world is not loaded, so the border is off.");
            return;
        }
        border.world = w;
        border.enabled = y.getBoolean("enabled");
        border.centerX = y.getDouble("center-x");
        border.centerZ = y.getDouble("center-z");
        border.fill = y.getInt("fill");
        border.goal = y.getString("goal", "");
        renderer.fillBottom = y.getDouble("fill-bottom");
        renderer.shownFill = border.fill;
        border.snapTo(Math.max(MIN, y.getInt("size", 130)));
    }

    // ---- commands ----

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (a.length < 2 || !a[0].equalsIgnoreCase("border")) return false;
        String sub = a[1].toLowerCase();
        switch (sub) {
            case "set" -> {
                Integer n = number(s, a, "size", MIN, MAX);
                if (n == null) return true;
                setBorder(n);
                s.sendMessage("The border is now " + n + " wide.");
            }
            case "grow" -> {
                if (off(s)) return true;
                Integer n = number(s, a, "blocks", 2, MAX);
                if (n == null) return true;
                s.sendMessage("The border grows to " + growBorder(n) + ".");
            }
            case "fill" -> {
                if (off(s)) return true;
                Integer n = number(s, a, "percent", 0, 100);
                if (n == null) return true;
                fillBorder(n, String.join(" ", List.of(a).subList(3, a.length)));
                s.sendMessage("The wall is " + n + "% full.");
            }
            case "center" -> {
                if (!(s instanceof Player p)) {
                    s.sendMessage("Only a player can do that: it uses where you stand.");
                    return true;
                }
                center(p.getLocation());
                setBorder(border.size);
                s.sendMessage("The border is now centred on you, " + border.size + " wide.");
            }
            case "on" -> {
                setBorder(border.size);
                s.sendMessage("The border is on, " + border.size + " wide.");
            }
            case "off" -> {
                cancelGrow();
                border.enabled = false;
                save();
                s.sendMessage("The border is off.");
            }
            case "info" -> s.sendMessage(border.enabled
                ? "Border: " + border.size + " wide around " + (int) border.centerX + ", " + (int) border.centerZ
                    + " in " + border.world.getName() + ", " + border.fill + "% full, "
                    + renderer.displayCount() + " text displays."
                : "The border is off.");
            default -> { return false; }
        }
        return true;
    }

    private boolean off(CommandSender s) {
        if (border.enabled) return false;
        s.sendMessage("The border is off. Turn it on with /smp border set <size>.");
        return true;
    }

    private Integer number(CommandSender s, String[] a, String name, int min, int max) {
        try {
            int n = Integer.parseInt(a[2]);
            if (n >= min && n <= max) return n;
        } catch (ArrayIndexOutOfBoundsException | NumberFormatException ignored) {
            // handled below
        }
        s.sendMessage(Component.text("Give a " + name + " from " + min + " to " + max + ".", NamedTextColor.RED));
        return null;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        Stream<String> options = switch (a.length) {
            case 1 -> Stream.of("border");
            case 2 -> Stream.of("set", "grow", "fill", "center", "info", "on", "off");
            case 3 -> switch (a[1].toLowerCase()) {
                case "set" -> Stream.of("10", "40", "130");
                case "grow" -> Stream.of("10", "30");
                case "fill" -> Stream.of("0", "50", "80", "100");
                default -> Stream.empty();
            };
            default -> Stream.empty();
        };
        return options.filter(o -> o.startsWith(a[a.length - 1].toLowerCase())).toList();
    }
}
