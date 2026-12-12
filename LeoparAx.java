package com.leoparax;

import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class LeoparAx extends JavaPlugin implements CommandExecutor, TabCompleter {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private ShulkerManager manager;
    private DupeGuard dupeGuard;

    private boolean openFromOffhand;
    private boolean requireSneaking;
    private boolean openOnBlockWhileSneaking;
    private boolean playSounds;
    private final Set<Material> blacklist = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadSettings();

        manager = new ShulkerManager(this);
        dupeGuard = new DupeGuard(this);
        dupeGuard.reload();
        getServer().getPluginManager().registerEvents(new ShulkerListener(this, manager), this);

        PluginCommand command = getCommand("leoparax");
        if (command != null) {
            command.setExecutor(this);
            command.setTabCompleter(this);
        }
        getLogger().info("LeoparAx aktif!");
    }

    @Override
    public void onDisable() {
        if (manager != null) {
            manager.closeAll();
        }
    }

    public void loadSettings() {
        reloadConfig();
        FileConfiguration cfg = getConfig();
        openFromOffhand = cfg.getBoolean("settings.open-from-offhand", true);
        requireSneaking = cfg.getBoolean("settings.require-sneaking", false);
        openOnBlockWhileSneaking = cfg.getBoolean("settings.open-on-block-while-sneaking", false);
        playSounds = cfg.getBoolean("settings.play-sounds", true);

        blacklist.clear();
        for (String name : cfg.getStringList("settings.blacklist")) {
            Material material = Material.matchMaterial(name);
            if (material == null) {
                getLogger().warning("Gecersiz material (blacklist): " + name);
            } else {
                blacklist.add(material);
            }
        }
    }

    public void send(CommandSender to, String key) {
        String prefix = getConfig().getString("messages.prefix", "");
        String raw = getConfig().getString("messages." + key, key);
        to.sendMessage(MM.deserialize(prefix + raw));
    }

    public boolean openFromOffhand() {
        return openFromOffhand;
    }

    public boolean requireSneaking() {
        return requireSneaking;
    }

    public boolean openOnBlockWhileSneaking() {
        return openOnBlockWhileSneaking;
    }

    public boolean playSounds() {
        return playSounds;
    }

    public Set<Material> blacklist() {
        return blacklist;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("leoparax.admin")) {
            send(sender, "no-permission");
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
            loadSettings();
            if (dupeGuard != null) {
                dupeGuard.reload();
            }
            send(sender, "reloaded");
            return true;
        }
        send(sender, "usage");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1 && sender.hasPermission("leoparax.admin")) {
            return List.of("reload");
        }
        return List.of();
    }
}
