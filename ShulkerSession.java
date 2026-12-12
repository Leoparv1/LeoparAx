package com.leoparax;

import org.bukkit.inventory.Inventory;

import java.util.UUID;

/**
 * Bir oyuncunun acik shulker oturumu.
 *
 * @param id   bu oturuma ozel benzersiz ID (esyanin uzerine yazilir)
 * @param gui  oyuncuya gosterilen 27'lik envanter
 * @param slot shulker'in acildigi andaki slotu (sadece ipucu, asil arama ID ile yapilir)
 */
public record ShulkerSession(UUID id, Inventory gui, int slot) {
}
