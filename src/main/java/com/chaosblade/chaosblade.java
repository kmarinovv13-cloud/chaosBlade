package com.chaosblade;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.RayTraceResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

public final class ChaosBlade extends JavaPlugin implements Listener, TabExecutor {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final Random random = new Random();
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private NamespacedKey swordKey;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        swordKey = new NamespacedKey(this, "chaos_blade");
        getServer().getPluginManager().registerEvents(this, this);

        PluginCommand command = getCommand("chaosblade");
        if (command != null) {
            command.setExecutor(this);
            command.setTabCompleter(this);
        }
    }

    // ------------------------------------------------------------------ item

    private ItemStack createSword() {
        FileConfiguration cfg = getConfig();

        Material material = Material.matchMaterial(cfg.getString("sword.material", "NETHERITE_SWORD"));
        if (material == null || material.isAir() || !material.isItem()) {
            getLogger().warning("Invalid sword.material in config, using NETHERITE_SWORD.");
            material = Material.NETHERITE_SWORD;
        }

        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();

        meta.displayName(noItalic(MM.deserialize(cfg.getString("sword.name", "<dark_purple>Chaos Blade"))));

        List<Component> lore = new ArrayList<>();
        for (String line : cfg.getStringList("sword.lore")) {
            lore.add(noItalic(MM.deserialize(line)));
        }
        meta.lore(lore);

        meta.setEnchantmentGlintOverride(cfg.getBoolean("sword.glow", true));

        String model = cfg.getString("sword.item-model", "");
        if (model != null && !model.isBlank()) {
            NamespacedKey key = NamespacedKey.fromString(model.trim());
            if (key == null) {
                getLogger().warning("sword.item-model is not a valid key: " + model);
            } else {
                try {
                    meta.setItemModel(key);
                } catch (Throwable t) {
                    getLogger().warning("item-model is not supported on this server version.");
                }
            }
        }

        meta.getPersistentDataContainer().set(swordKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isSword(ItemStack item) {
        if (item == null || !item.hasItemMeta()) {
            return false;
        }
        return item.getItemMeta().getPersistentDataContainer().has(swordKey, PersistentDataType.BYTE);
    }

    private static Component noItalic(Component component) {
        return component.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    // ------------------------------------------------------------------ using the sword

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }

        // Don't hijack right-clicks on chests, doors, buttons and so on.
        if (action == Action.RIGHT_CLICK_BLOCK
                && event.getClickedBlock() != null
                && event.getClickedBlock().getType().isInteractable()) {
            return;
        }

        Player player = event.getPlayer();
        if (!isSword(player.getInventory().getItemInMainHand())) {
            return;
        }
        if (!player.hasPermission("chaosblade.use")) {
            return;
        }

        cast(player);
    }

    private void cast(Player player) {
        FileConfiguration cfg = getConfig();
        long now = System.currentTimeMillis();

        long readyAt = cooldowns.getOrDefault(player.getUniqueId(), 0L);
        if (now < readyAt) {
            long secondsLeft = (long) Math.ceil((readyAt - now) / 1000.0);
            player.sendActionBar(message("messages.on-cooldown",
                    "<red>Chaos Blade recharging: <yellow><seconds>s",
                    Placeholder.unparsed("seconds", String.valueOf(secondsLeft))));
            return;
        }

        Player target = findTarget(player);
        if (target == null) {
            player.sendActionBar(message("messages.no-target", "<gray>No player in range."));
            return;
        }

        if (target.hasPermission("chaosblade.immune")) {
            player.sendActionBar(message("messages.immune", "<gray><player> can't be scrambled.",
                    Placeholder.unparsed("player", target.getName())));
            return;
        }

        shuffleHotbar(target);

        player.sendActionBar(message("messages.scrambled", "<light_purple>You scrambled <player>'s hotbar!",
                Placeholder.unparsed("player", target.getName())));
        target.sendActionBar(message("messages.victim", "<red>Your hotbar was scrambled!"));

        long cooldownMillis = (long) (cfg.getDouble("cooldown-seconds", 60.0) * 1000.0);
        cooldowns.put(player.getUniqueId(), now + cooldownMillis);
    }

    private Player findTarget(Player player) {
        double range = getConfig().getDouble("range", 6.0);

        Location eye = player.getEyeLocation();
        RayTraceResult result = player.getWorld().rayTrace(
                eye,
                eye.getDirection(),
                range,
                FluidCollisionMode.NEVER,
                true,
                0.3,
                entity -> entity instanceof Player other
                        && !other.equals(player)
                        && other.getGameMode() != GameMode.SPECTATOR);

        if (result == null) {
            return null;
        }
        Entity hit = result.getHitEntity();
        return hit instanceof Player found ? found : null;
    }

    /** Randomly rearranges the 9 hotbar slots (0-8). The offhand and the rest of the inventory are untouched. */
    private void shuffleHotbar(Player target) {
        PlayerInventory inventory = target.getInventory();

        List<ItemStack> original = new ArrayList<>(9);
        for (int slot = 0; slot < 9; slot++) {
            ItemStack item = inventory.getItem(slot);
            original.add(item == null ? null : item.clone());
        }

        List<ItemStack> shuffled = new ArrayList<>(original);
        for (int attempt = 0; attempt < 10; attempt++) {
            Collections.shuffle(shuffled, random);
            if (!shuffled.equals(original)) {
                break;
            }
        }

        for (int slot = 0; slot < 9; slot++) {
            inventory.setItem(slot, shuffled.get(slot));
        }
        target.updateInventory();
    }

    private Component message(String path, String fallback, TagResolver... resolvers) {
        return MM.deserialize(getConfig().getString(path, fallback), resolvers);
    }

    // ------------------------------------------------------------------ commands

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(Component.text("Usage: /chaosblade <give [player]|reload>"));
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "reload" -> {
                if (!sender.hasPermission("chaosblade.reload")) {
                    sender.sendMessage(Component.text("You don't have permission to do that."));
                    return true;
                }
                reloadConfig();
                sender.sendMessage(Component.text("ChaosBlade config reloaded."));
            }
            case "give" -> {
                if (!sender.hasPermission("chaosblade.give")) {
                    sender.sendMessage(Component.text("You don't have permission to do that."));
                    return true;
                }
                Player target;
                if (args.length > 1) {
                    target = Bukkit.getPlayerExact(args[1]);
                } else if (sender instanceof Player self) {
                    target = self;
                } else {
                    target = null;
                }
                if (target == null) {
                    sender.sendMessage(Component.text("Player not found. Usage: /chaosblade give <player>"));
                    return true;
                }
                Map<Integer, ItemStack> leftover = target.getInventory().addItem(createSword());
                for (ItemStack extra : leftover.values()) {
                    target.getWorld().dropItemNaturally(target.getLocation(), extra);
                }
                sender.sendMessage(Component.text("Gave the Chaos Blade to " + target.getName() + "."));
            }
            default -> sender.sendMessage(Component.text("Usage: /chaosblade <give [player]|reload>"));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String typed = args[0].toLowerCase(Locale.ROOT);
            return List.of("give", "reload").stream().filter(s -> s.startsWith(typed)).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("give")) {
            String typed = args[1].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(typed))
                    .toList();
        }
        return List.of();
    }
}
