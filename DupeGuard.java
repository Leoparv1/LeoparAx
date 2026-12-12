package com.leoparax;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Kopya (dupe) dedektoru.
 *
 * Calisma mantigi:
 *  - Takip edilen, tek basina duran (stack'lenmeyen) esyalara (varsayilan: tum shulker kutulari)
 *    benzersiz bir "uid" damgasi vurulur.
 *  - Belirli araliklarla tum online oyuncularin envanteri, ender sandigi ve imlec (cursor) taranir.
 *  - Ayni uid iki yerde bulunursa -> kopya var demektir. Fazla kopyalar silinir, kayit tutulur,
 *    yetkililere haber verilir, istenirse ceza komutu calistirilir.
 *
 * Sinirlar: stack'lenen esyalar (elmas vb.) ayirt edilemez; sandiktaki kopyalar oyuncunun
 * envanterine girene kadar gorulmez.
 */
public final class DupeGuard {

    private static final int CURSOR = -1;
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final LeoparAx plugin;
    private final NamespacedKey uidKey;

    /** uid -> en son "tek basina" goruldugu oyuncu (hangi kopyanin orijinal oldugunu tahmin etmek icin). */
    private final Map<UUID, UUID> lastHolder = new LinkedHashMap<UUID, UUID>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, UUID> eldest) {
            return size() > 50_000;
        }
    };

    private BukkitTask task;
    private boolean enabled;
    private boolean trackShulkers;
    private boolean removeDuplicates;
    private boolean fileLogging;
    private List<String> punishCommands = List.of();
    private final Set<Material> trackedMaterials = new HashSet<>();

    private record Hit(Player holder, Inventory inv, int slot, String where, Material type) {
    }

    public DupeGuard(LeoparAx plugin) {
        this.plugin = plugin;
        this.uidKey = new NamespacedKey(plugin, "uid");
    }

    /** Ayarlari okur ve tarama gorevini (yeniden) baslatir. */
    public void reload() {
        if (task != null) {
            task.cancel();
            task = null;
        }

        FileConfiguration cfg = plugin.getConfig();
        enabled = cfg.getBoolean("anti-dupe.enabled", true);
        trackShulkers = cfg.getBoolean("anti-dupe.track-shulkers", true);
        removeDuplicates = cfg.getBoolean("anti-dupe.remove-duplicates", true);
        fileLogging = cfg.getBoolean("anti-dupe.log-to-file", true);
        punishCommands = cfg.getStringList("anti-dupe.punish-commands");

        trackedMaterials.clear();
        for (String name : cfg.getStringList("anti-dupe.tracked-materials")) {
            Material material = Material.matchMaterial(name);
            if (material == null) {
                plugin.getLogger().warning("Gecersiz material (anti-dupe.tracked-materials): " + name);
            } else {
                trackedMaterials.add(material);
            }
        }

        if (!enabled) {
            return;
        }
        long ticks = Math.max(1, cfg.getInt("anti-dupe.scan-interval-seconds", 5)) * 20L;
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::scanAll, ticks, ticks);
    }

    // ----------------------------------------------------------------- TARAMA

    private void scanAll() {
        Map<UUID, List<Hit>> seen = new HashMap<>();

        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.hasPermission("leoparax.bypass")) {
                continue;
            }
            collect(player, player.getInventory(), "envanter", seen);
            collect(player, player.getEnderChest(), "ender sandığı", seen);
            collectCursor(player, seen);
        }

        for (Map.Entry<UUID, List<Hit>> entry : seen.entrySet()) {
            List<Hit> hits = entry.getValue();
            if (hits.size() < 2) {
                lastHolder.put(entry.getKey(), hits.get(0).holder().getUniqueId());
            } else {
                handleDupe(entry.getKey(), hits);
            }
        }
    }

    private void collect(Player player, Inventory inv, String where, Map<UUID, List<Hit>> seen) {
        ItemStack[] contents = inv.getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (!isTracked(item)) {
                continue;
            }
            UUID uid = readUid(item);
            if (uid == null) {
                UUID fresh = UUID.randomUUID();
                writeUid(item, fresh);
                inv.setItem(slot, item);
                lastHolder.put(fresh, player.getUniqueId());
            } else {
                seen.computeIfAbsent(uid, k -> new ArrayList<>())
                        .add(new Hit(player, inv, slot, where, item.getType()));
            }
        }
    }

    private void collectCursor(Player player, Map<UUID, List<Hit>> seen) {
        ItemStack cursor = player.getItemOnCursor();
        if (!isTracked(cursor)) {
            return;
        }
        UUID uid = readUid(cursor);
        if (uid == null) {
            UUID fresh = UUID.randomUUID();
            writeUid(cursor, fresh);
            player.setItemOnCursor(cursor);
            lastHolder.put(fresh, player.getUniqueId());
        } else {
            seen.computeIfAbsent(uid, k -> new ArrayList<>())
                    .add(new Hit(player, null, CURSOR, "imleç", cursor.getType()));
        }
    }

    // ------------------------------------------------------------ KOPYA BULUNDU

    private void handleDupe(UUID uid, List<Hit> hits) {
        // Orijinal: bu uid'yi en son tek basina tutan oyuncudaki kopya. Yoksa ilk bulunan.
        UUID legit = lastHolder.get(uid);
        Hit keep = hits.get(0);
        if (legit != null) {
            for (Hit hit : hits) {
                if (hit.holder().getUniqueId().equals(legit)) {
                    keep = hit;
                    break;
                }
            }
        }

        Set<Player> offenders = new LinkedHashSet<>();
        StringBuilder details = new StringBuilder();
        for (Hit hit : hits) {
            if (details.length() > 0) {
                details.append(", ");
            }
            details.append(hit.holder().getName()).append(" (").append(hit.where());
            if (hit.slot() >= 0) {
                details.append(" #").append(hit.slot());
            }
            details.append(')');

            if (hit == keep) {
                continue;
            }
            offenders.add(hit.holder());
            if (removeDuplicates) {
                removeHit(hit);
            }
        }
        lastHolder.put(uid, keep.holder().getUniqueId());

        String item = keep.type().name();
        StringBuilder names = new StringBuilder();
        for (Player offender : offenders) {
            if (names.length() > 0) {
                names.append(", ");
            }
            names.append(offender.getName());
        }

        String summary = "uid=" + uid + " esya=" + item + " kopya=" + hits.size()
                + " korunan=" + keep.holder().getName()
                + " suclu=" + names
                + " silindi=" + removeDuplicates
                + " detay=[" + details + "]";
        plugin.getLogger().warning("[Anti-Dupe] " + summary);
        writeLog(summary);

        alert(names.toString(), item, hits.size(), details.toString());

        for (Player offender : offenders) {
            for (String command : punishCommands) {
                String cmd = command.startsWith("/") ? command.substring(1) : command;
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                        cmd.replace("%player%", offender.getName()).replace("%item%", item));
            }
        }
    }

    private void removeHit(Hit hit) {
        if (hit.slot() == CURSOR) {
            hit.holder().setItemOnCursor(null);
        } else {
            hit.inv().setItem(hit.slot(), null);
        }
    }

    private void alert(String players, String item, int count, String details) {
        String prefix = plugin.getConfig().getString("messages.prefix", "");
        String raw = plugin.getConfig().getString("messages.dupe-alert", "Dupe: %player% %item%");
        Component message = MM.deserialize(prefix + raw
                .replace("%player%", players)
                .replace("%item%", item)
                .replace("%count%", String.valueOf(count))
                .replace("%details%", details));
        for (Player staff : Bukkit.getOnlinePlayers()) {
            if (staff.hasPermission("leoparax.alerts")) {
                staff.sendMessage(message);
            }
        }
    }

    private void writeLog(String line) {
        if (!fileLogging) {
            return;
        }
        Path path = plugin.getDataFolder().toPath().resolve("dupe-log.txt");
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path,
                    "[" + TIME.format(LocalDateTime.now()) + "] " + line + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ex) {
            plugin.getLogger().warning("dupe-log.txt yazilamadi: " + ex.getMessage());
        }
    }

    // ----------------------------------------------------------- YARDIMCILAR

    private boolean isTracked(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        // Sadece tekli ve stack'lenmeyen esyalar: boylece bolme/birlestirme yanlis alarm uretmez.
        if (item.getAmount() != 1 || item.getMaxStackSize() != 1) {
            return false;
        }
        Material type = item.getType();
        return (trackShulkers && Tag.SHULKER_BOXES.isTagged(type)) || trackedMaterials.contains(type);
    }

    private UUID readUid(ItemStack item) {
        if (!item.hasItemMeta()) {
            return null;
        }
        String raw = item.getItemMeta().getPersistentDataContainer().get(uidKey, PersistentDataType.STRING);
        if (raw == null) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private void writeUid(ItemStack item, UUID uid) {
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.getPersistentDataContainer().set(uidKey, PersistentDataType.STRING, uid.toString());
        item.setItemMeta(meta);
    }
}
