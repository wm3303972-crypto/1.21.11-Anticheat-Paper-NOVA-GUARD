package de.novaguard.check;

import de.novaguard.NovaGuard;
import de.novaguard.PlayerData;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Meldet Spieler, die auffällig viele Erze abbauen (X-Ray Verdacht). */
public final class OreCheck implements Listener {

    private record Group(String id, String name, int max) {
    }

    private final NovaGuard plugin;
    private final Map<Material, Group> ores = new EnumMap<>(Material.class);
    private final Map<String, Group> groups = new LinkedHashMap<>();

    /** Von Spielern gesetzte Erze (z.B. mit Behutsamkeit) zählen nicht. */
    private final Set<String> placed = Collections.newSetFromMap(new LinkedHashMap<String, Boolean>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 20_000;
        }
    });

    public OreCheck(NovaGuard plugin) {
        this.plugin = plugin;
    }

    public void load() {
        ores.clear();
        groups.clear();
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("ores.groups");
        if (section == null) {
            return;
        }
        for (String id : section.getKeys(false)) {
            Group group = new Group(id, section.getString(id + ".name", id),
                    Math.max(1, section.getInt(id + ".max", 20)));
            groups.put(id, group);
            for (String name : section.getStringList(id + ".blocks")) {
                Material material = Material.matchMaterial(name);
                if (material == null) {
                    plugin.getLogger().warning("Unbekannter Block in der config.yml: " + name);
                } else {
                    ores.put(material, group);
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (ores.containsKey(event.getBlockPlaced().getType())) {
            placed.add(key(event.getBlockPlaced()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Group group = ores.get(event.getBlock().getType());
        Player player = event.getPlayer();
        if (group == null || placed.remove(key(event.getBlock())) || !plugin.isEnabled("xray")
                || plugin.isBypassing(player) || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        PlayerData data = plugin.data(player);
        long window = window();
        int amount = PlayerData.count(data.ores.computeIfAbsent(group.id(), id -> new ArrayDeque<>()), window);
        report(player, data, group.id(), amount, group.max(), group.name());

        int total = counts(data).values().stream().mapToInt(Integer::intValue).sum();
        report(player, data, "total", total, plugin.getConfig().getInt("ores.total-max", 120), "Erze insgesamt");
    }

    /** Meldet beim Erreichen der Grenze und danach bei jeder weiteren halben Grenze. */
    private void report(Player player, PlayerData data, String id, int amount, int max, String name) {
        if (amount < max) {
            data.oreReported.remove(id);
            return;
        }
        Integer last = data.oreReported.get(id);
        if (last != null && amount < last + Math.max(1, max / 2)) {
            return;
        }
        data.oreReported.put(id, amount);
        // Jede Erz-Meldung soll ankommen, auch kurz nach der vorherigen
        data.lastAlert.remove("xray");
        plugin.alerts().flag(player, "xray", amount + "x " + name + " in "
                + plugin.getConfig().getInt("ores.window-minutes", 10) + " Min, Höhe Y="
                + player.getLocation().getBlockY());
    }

    /** Anzahl abgebauter Erze im Zeitfenster, pro Gruppe (mit Anzeigename). */
    public Map<String, Integer> counts(PlayerData data) {
        Map<String, Integer> result = new LinkedHashMap<>();
        long oldest = System.currentTimeMillis() - window();
        data.ores.forEach((id, times) -> {
            PlayerData.prune(times, oldest);
            Group group = groups.get(id);
            if (group != null && !times.isEmpty()) {
                result.put(group.name(), times.size());
            }
        });
        return result;
    }

    private long window() {
        return Math.max(1, plugin.getConfig().getInt("ores.window-minutes", 10)) * 60_000L;
    }

    private static String key(Block block) {
        return block.getWorld().getName() + ':' + block.getX() + ':' + block.getY() + ':' + block.getZ();
    }
}
