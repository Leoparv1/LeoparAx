package com.leoparax;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Dupe korumali shulker yoneticisi.
 *
 * Ana fikirler:
 *  1) Her acilista esyaya rastgele bir oturum ID'si yazilir. Icerik, kapanista "su slota" degil
 *     "bu ID'ye sahip esyaya" yazilir. Boylece slot degistirme / esya degistirme ile kopya olmaz.
 *  2) Oturum acikken o ID'li esyaya dokunmak engellenir (listener'da).
 *  3) Icerik her degisiklikte esyaya anlik yazilir (write-through): olum, cikis, restart, crash
 *     durumlarinda eski/bayat bir icerik geri yazilmaz.
 *  4) Kapanista esya bulunamazsa HICBIR sey yapilmaz (esya asla geri verilmez/kopyalanmaz).
 */
public final class ShulkerManager {

    public static final int OFFHAND_SLOT = 40;

    private final LeoparAx plugin;
    private final NamespacedKey sessionKey;
    private final Map<UUID, ShulkerSession> sessions = new HashMap<>();
    private final Set<UUID> activeIds = new HashSet<>();

    public ShulkerManager(LeoparAx plugin) {
        this.plugin = plugin;
        this.sessionKey = new NamespacedKey(plugin, "session");
    }

    public ShulkerSession get(Player player) {
        return sessions.get(player.getUniqueId());
    }

    // ------------------------------------------------------------------ ACMA

    public boolean open(Player player, int slot) {
        UUID uuid = player.getUniqueId();
        if (sessions.containsKey(uuid)) {
            return false;
        }

        PlayerInventory inv = player.getInventory();
        ItemStack item = inv.getItem(slot);
        if (item == null || !Tag.SHULKER_BOXES.isTagged(item.getType())) {
            return false;
        }
        if (item.getAmount() != 1) {
            plugin.send(player, "stack-error");
            return false;
        }
        if (!(item.getItemMeta() instanceof BlockStateMeta meta)
                || !(meta.getBlockState() instanceof ShulkerBox box)) {
            return false;
        }

        UUID id = UUID.randomUUID();

        Component title = (meta.hasDisplayName() && meta.displayName() != null)
                ? meta.displayName()
                : Component.translatable(item.getType().translationKey());

        ShulkerHolder holder = new ShulkerHolder();
        Inventory gui = Bukkit.createInventory(holder, 27, title);
        holder.setInventory(gui);
        gui.setContents(box.getInventory().getContents());

        // Esyayi isaretle
        meta.getPersistentDataContainer().set(sessionKey, PersistentDataType.STRING, id.toString());
        item.setItemMeta(meta);
        inv.setItem(slot, item);

        sessions.put(uuid, new ShulkerSession(id, gui, slot));
        activeIds.add(id);

        InventoryView view = player.openInventory(gui);
        if (view == null) {
            // Baska bir plugin acilmayi iptal etti -> geri al
            sessions.remove(uuid);
            activeIds.remove(id);
            ItemStack current = inv.getItem(slot);
            if (current != null && strip(current)) {
                inv.setItem(slot, current);
            }
            return false;
        }

        playSound(player, Sound.BLOCK_SHULKER_BOX_OPEN);
        return true;
    }

    // ------------------------------------------------------------- KAYDETME

    /** Oyuncunun oturumunu kapatir ve icerigi son kez esyaya yazar. */
    public void close(Player player) {
        ShulkerSession session = sessions.remove(player.getUniqueId());
        if (session == null) {
            return;
        }
        activeIds.remove(session.id());
        write(player, session, true);
        playSound(player, Sound.BLOCK_SHULKER_BOX_CLOSE);
    }

    /** Acik oturumun icerigini (oturumu kapatmadan) esyaya yazar. */
    public void sync(Player player) {
        ShulkerSession session = sessions.get(player.getUniqueId());
        if (session != null) {
            write(player, session, false);
        }
    }

    /** Bir tick sonra senkronla (envanter degisikligi uygulandiktan sonra). */
    public void scheduleSync(Player player) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                sync(player);
            }
        });
    }

    public void closeAll() {
        for (UUID uuid : new ArrayList<>(sessions.keySet())) {
            ShulkerSession session = sessions.remove(uuid);
            if (session == null) {
                continue;
            }
            activeIds.remove(session.id());
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                write(player, session, true);
                player.closeInventory();
            }
        }
    }

    private void write(Player player, ShulkerSession session, boolean finish) {
        PlayerInventory inv = player.getInventory();
        int slot = findSlot(inv, session);
        if (slot < 0) {
            return; // esya yok -> hicbir sey yapma (dupe olmasin)
        }
        ItemStack item = inv.getItem(slot);
        if (item == null) {
            return;
        }
        if (!(item.getItemMeta() instanceof BlockStateMeta meta)
                || !(meta.getBlockState() instanceof ShulkerBox box)) {
            return;
        }

        box.getInventory().setContents(session.gui().getContents());
        meta.setBlockState(box);
        if (finish) {
            meta.getPersistentDataContainer().remove(sessionKey);
        }
        item.setItemMeta(meta);
        inv.setItem(slot, item);
    }

    private int findSlot(PlayerInventory inv, ShulkerSession session) {
        if (hasSessionId(inv.getItem(session.slot()), session.id())) {
            return session.slot();
        }
        ItemStack[] all = inv.getContents();
        for (int i = 0; i < all.length; i++) {
            if (hasSessionId(all[i], session.id())) {
                return i;
            }
        }
        return -1;
    }

    // ----------------------------------------------------------- YARDIMCILAR

    private UUID readId(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return null;
        }
        String raw = item.getItemMeta().getPersistentDataContainer().get(sessionKey, PersistentDataType.STRING);
        if (raw == null) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private boolean hasSessionId(ItemStack item, UUID id) {
        return id.equals(readId(item));
    }

    /** Su an ACIK olan bir oturumun shulker'i mi? (dokunulmamali) */
    public boolean isLocked(ItemStack item) {
        UUID id = readId(item);
        return id != null && activeIds.contains(id);
    }

    /** Shulker'in icine konulamayacak esya mi? (shulker kutulari + blacklist) */
    public boolean isForbidden(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        return Tag.SHULKER_BOXES.isTagged(item.getType()) || plugin.blacklist().contains(item.getType());
    }

    /** Esyadan oturum etiketini siler. Degisiklik olduysa true. */
    public boolean strip(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (!pdc.has(sessionKey, PersistentDataType.STRING)) {
            return false;
        }
        pdc.remove(sessionKey);
        item.setItemMeta(meta);
        return true;
    }

    /** Oyuncu girince envanterdeki eski (restart/crash'ten kalma) etiketleri temizler. */
    public void cleanStale(Player player) {
        PlayerInventory inv = player.getInventory();
        ItemStack[] all = inv.getContents();
        for (int i = 0; i < all.length; i++) {
            ItemStack item = all[i];
            if (item != null && !isLocked(item) && strip(item)) {
                inv.setItem(i, item);
            }
        }
    }

    private void playSound(Player player, Sound sound) {
        if (plugin.playSounds()) {
            player.playSound(player.getLocation(), sound, 1.0f, 1.0f);
        }
    }
}
