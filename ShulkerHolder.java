package com.leoparax;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** LeoparAx GUI'lerini taninmak icin kullanilan holder. */
public final class ShulkerHolder implements InventoryHolder {

    private Inventory inventory;

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
