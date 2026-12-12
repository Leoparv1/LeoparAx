package com.leoparax;

import org.bukkit.Tag;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public final class ShulkerListener implements Listener {

    private final LeoparAx plugin;
    private final ShulkerManager manager;

    public ShulkerListener(LeoparAx plugin, ShulkerManager manager) {
        this.plugin = plugin;
        this.manager = manager;
    }

    // ------------------------------------------------------------ ACMA

    // NOT: RIGHT_CLICK_AIR eventleri varsayilan olarak "cancelled" gelir,
    // bu yuzden ignoreCancelled KULLANMIYORUZ.
    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        Action action = e.getAction();
        Player player = e.getPlayer();

        boolean air = action == Action.RIGHT_CLICK_AIR;
        boolean block = action == Action.RIGHT_CLICK_BLOCK
                && plugin.openOnBlockWhileSneaking()
                && player.isSneaking();
        if (!air && !block) {
            return;
        }

        EquipmentSlot hand = e.getHand();
        if (hand == null) {
            return;
        }
        if (hand == EquipmentSlot.OFF_HAND && !plugin.openFromOffhand()) {
            return;
        }

        ItemStack item = e.getItem();
        if (item == null || !Tag.SHULKER_BOXES.isTagged(item.getType())) {
            return;
        }
        if (plugin.requireSneaking() && !player.isSneaking()) {
            return;
        }
        if (!player.hasPermission("leoparax.use")) {
            return;
        }

        e.setCancelled(true);

        int slot = (hand == EquipmentSlot.HAND)
                ? player.getInventory().getHeldItemSlot()
                : ShulkerManager.OFFHAND_SLOT;
        manager.open(player, slot);
    }

    // ------------------------------------------------------- ENVANTER

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (manager.get(player) == null) {
            return;
        }
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof ShulkerHolder)) {
            return;
        }

        PlayerInventory inv = player.getInventory();
        ClickType click = e.getClick();

        // Hotbar tusu ile degistirilecek esya
        ItemStack hotbarItem = null;
        if (click == ClickType.NUMBER_KEY) {
            int button = e.getHotbarButton();
            if (button >= 0 && button < 9) {
                hotbarItem = inv.getItem(button);
            }
        }
        ItemStack offhandItem = (click == ClickType.SWAP_OFFHAND) ? inv.getItemInOffHand() : null;

        // 1) Acik olan shulker'a ASLA dokunulamaz (tasi, drop, swap, kopyala...)
        if (manager.isLocked(e.getCurrentItem())
                || manager.isLocked(e.getCursor())
                || manager.isLocked(hotbarItem)
                || manager.isLocked(offhandItem)) {
            e.setCancelled(true);
            return;
        }

        // 2) Yasak esya (shulker / blacklist) shulker'in icine girmesin
        int raw = e.getRawSlot();
        int topSize = top.getSize();
        boolean clickedTop = raw >= 0 && raw < topSize;
        boolean blocked;
        if (clickedTop) {
            blocked = manager.isForbidden(e.getCursor())
                    || manager.isForbidden(hotbarItem)
                    || manager.isForbidden(offhandItem);
        } else {
            blocked = e.isShiftClick() && raw >= topSize && manager.isForbidden(e.getCurrentItem());
        }
        if (blocked) {
            e.setCancelled(true);
            plugin.send(player, "blocked-item");
            return;
        }

        // 3) Degisiklik tick sonunda esyaya yazilsin
        manager.scheduleSync(player);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent e) {
        if (!(e.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (manager.get(player) == null) {
            return;
        }
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof ShulkerHolder)) {
            return;
        }

        int topSize = top.getSize();
        boolean touchesTop = e.getRawSlots().stream().anyMatch(slot -> slot < topSize);
        if (!touchesTop) {
            return;
        }

        ItemStack dragged = e.getOldCursor();
        if (manager.isForbidden(dragged) || manager.isLocked(dragged)) {
            e.setCancelled(true);
            plugin.send(player, "blocked-item");
            return;
        }
        manager.scheduleSync(player);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getPlayer() instanceof Player player)) {
            return;
        }
        if (e.getInventory().getHolder() instanceof ShulkerHolder) {
            manager.close(player);
        }
    }

    // ------------------------------------------- EK KORUMALAR (hack client vb.)

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        if (manager.isLocked(e.getItemDrop().getItemStack())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent e) {
        if (manager.isLocked(e.getMainHandItem()) || manager.isLocked(e.getOffHandItem())) {
            e.setCancelled(true);
        }
    }

    // ------------------------------------------------- CIKIS / OLUM / GIRIS

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        manager.close(e.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        manager.cleanStale(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        // Dusen shulker'larda bayat oturum etiketi kalmasin
        for (ItemStack drop : e.getDrops()) {
            manager.strip(drop);
        }
    }
}
