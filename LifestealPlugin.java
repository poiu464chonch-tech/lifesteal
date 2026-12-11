package fr.exemple.lifesteal;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public class LifestealPlugin extends JavaPlugin implements Listener, TabExecutor {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private File dataFile;
    private YamlConfiguration data;
    private NamespacedKey heartKey;
    private TrimEffects trimEffects;

    // ------------------------------------------------------------
    // Cycle de vie
    // ------------------------------------------------------------

    @Override
    public void onEnable() {
        saveDefaultConfig();
        heartKey = new NamespacedKey(this, "heart_item");
        dataFile = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(dataFile);

        Bukkit.getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("lifesteal")).setExecutor(this);
        Objects.requireNonNull(getCommand("lifesteal")).setTabCompleter(this);

        trimEffects = new TrimEffects(this);
        trimEffects.load();
    }

    @Override
    public void onDisable() {
        if (trimEffects != null) trimEffects.shutdown();
        saveData();
    }

    // ------------------------------------------------------------
    // Configuration et messages
    // ------------------------------------------------------------

    private int minHearts() { return getConfig().getInt("min-hearts", 3); }
    private int maxHearts() { return getConfig().getInt("max-hearts", 20); }

    private Component msg(String key, String... replacements) {
        String text = getConfig().getString("messages." + key, key);
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            text = text.replace(replacements[i], replacements[i + 1]);
        }
        return LEGACY.deserialize(text);
    }

    private void say(CommandSender sender, String legacyText) {
        sender.sendMessage(LEGACY.deserialize(legacyText));
    }

    // ------------------------------------------------------------
    // Données (data.yml)
    // ------------------------------------------------------------

    private int getHearts(UUID id) {
        return data.getInt("hearts." + id, getConfig().getInt("starting-hearts", 10));
    }

    private void setHearts(UUID id, int hearts) {
        data.set("hearts." + id, hearts);
        saveData();
    }

    private boolean isEliminated(UUID id) {
        return data.getBoolean("eliminated." + id, false);
    }

    private void setEliminated(UUID id, boolean value) {
        data.set("eliminated." + id, value ? Boolean.TRUE : null);
        saveData();
    }

    private void saveData() {
        try {
            data.save(dataFile);
        } catch (IOException e) {
            getLogger().severe("Impossible de sauvegarder data.yml : " + e.getMessage());
        }
    }

    // ------------------------------------------------------------
    // Application des cœurs
    // ------------------------------------------------------------

    private void applyHearts(Player p) {
        int hearts = Math.min(Math.max(getHearts(p.getUniqueId()), minHearts()), maxHearts());
        AttributeInstance attr = p.getAttribute(Attribute.MAX_HEALTH);
        if (attr == null) return;
        attr.setBaseValue(hearts * 2.0);
        if (p.getHealth() > attr.getValue()) {
            p.setHealth(attr.getValue());
        }
    }

    private void eliminate(Player p) {
        setEliminated(p.getUniqueId(), true);
        p.setGameMode(GameMode.SPECTATOR);
        p.sendMessage(msg("eliminated"));
    }

    // ------------------------------------------------------------
    // Objet "Cœur de vie" (fragment de poterie en cœur + modèle personnalisé)
    // ------------------------------------------------------------

    private ItemStack createHeartItem(int amount) {
        ItemStack item = new ItemStack(Material.HEART_POTTERY_SHERD, amount);
        ItemMeta meta = item.getItemMeta();

        String name = getConfig().getString("heart-item-name", "&cCœur de vie");
        meta.displayName(LEGACY.deserialize(name).decoration(TextDecoration.ITALIC, false));

        CustomModelDataComponent cmd = meta.getCustomModelDataComponent();
        cmd.setFloats(List.of(1.0f));
        meta.setCustomModelDataComponent(cmd);

        meta.getPersistentDataContainer().set(heartKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isHeartItem(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(heartKey, PersistentDataType.BYTE);
    }

    // ------------------------------------------------------------
    // Événements
    // ------------------------------------------------------------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        applyHearts(p);
        if (isEliminated(p.getUniqueId())) {
            p.setGameMode(GameMode.SPECTATOR);
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();
        int min = minHearts();
        int max = maxHearts();

        int victimHearts = Math.max(getHearts(victim.getUniqueId()) - 1, min);
        setHearts(victim.getUniqueId(), victimHearts);
        victim.sendMessage(msg("lost", "%hearts%", String.valueOf(victimHearts)));

        if (killer != null && !killer.equals(victim)) {
            int killerHearts = getHearts(killer.getUniqueId());
            if (killerHearts < max) {
                killerHearts++;
                setHearts(killer.getUniqueId(), killerHearts);
                applyHearts(killer);
                killer.sendMessage(msg("stolen",
                        "%victim%", victim.getName(),
                        "%hearts%", String.valueOf(killerHearts)));
            } else {
                killer.sendMessage(msg("max-reached"));
                victim.getWorld().dropItemNaturally(victim.getLocation(), createHeartItem(1));
            }
        }

        if (getConfig().getBoolean("eliminate-at-min", false) && victimHearts <= min) {
            setEliminated(victim.getUniqueId(), true);
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        // Un tick plus tard : l'attribut doit être appliqué après le respawn
        Bukkit.getScheduler().runTask(this, () -> {
            applyHearts(p);
            if (isEliminated(p.getUniqueId())) {
                eliminate(p);
            }
        });
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (e.getHand() != EquipmentSlot.HAND) return;

        Player p = e.getPlayer();
        ItemStack item = p.getInventory().getItemInMainHand();
        if (!isHeartItem(item)) return;
        e.setCancelled(true);

        int hearts = getHearts(p.getUniqueId());
        if (hearts >= maxHearts()) {
            p.sendMessage(msg("max-reached"));
            return;
        }
        item.setAmount(item.getAmount() - 1);
        hearts++;
        setHearts(p.getUniqueId(), hearts);
        applyHearts(p);
        p.sendMessage(msg("consumed", "%hearts%", String.valueOf(hearts)));
    }

    /**
     * - Empêche d'utiliser le cœur comme ingrédient (pot décoré, etc.).
     * - Bloque la duplication des modèles de trims (sécurité en plus de la suppression des recettes).
     */
    @EventHandler
    public void onPrepareCraft(PrepareItemCraftEvent e) {
        for (ItemStack it : e.getInventory().getMatrix()) {
            if (isHeartItem(it)) {
                e.getInventory().setResult(null);
                return;
            }
        }
        ItemStack result = e.getInventory().getResult();
        if (result != null
                && getConfig().getBoolean("trim-effects.block-trim-duplication", true)
                && result.getType().name().endsWith("_ARMOR_TRIM_SMITHING_TEMPLATE")) {
            e.getInventory().setResult(null);
        }
    }

    // ------------------------------------------------------------
    // Commandes
    // ------------------------------------------------------------

    @SuppressWarnings("deprecation")
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 0) {
            say(sender, "&e/lifesteal <withdraw|revive|set|give|reload>");
            return true;
        }

        switch (args[0].toLowerCase()) {

            case "withdraw" -> {
                if (!(sender instanceof Player p)) {
                    say(sender, "&cCommande réservée aux joueurs.");
                    return true;
                }
                int n = 1;
                if (args.length > 1) {
                    try {
                        n = Math.max(1, Integer.parseInt(args[1]));
                    } catch (NumberFormatException ex) {
                        say(sender, "&cNombre invalide.");
                        return true;
                    }
                }
                int hearts = getHearts(p.getUniqueId());
                if (hearts - n < minHearts()) {
                    p.sendMessage(msg("withdraw-fail", "%min%", String.valueOf(minHearts())));
                    return true;
                }
                setHearts(p.getUniqueId(), hearts - n);
                applyHearts(p);
                p.getInventory().addItem(createHeartItem(n)).values()
                        .forEach(rest -> p.getWorld().dropItemNaturally(p.getLocation(), rest));
                p.sendMessage(msg("withdraw-ok", "%n%", String.valueOf(n)));
            }

            case "revive" -> {
                if (!sender.hasPermission("lifesteal.admin")) {
                    sender.sendMessage(msg("no-permission"));
                    return true;
                }
                if (args.length < 2) {
                    say(sender, "&e/lifesteal revive <joueur>");
                    return true;
                }
                OfflinePlayer target = Bukkit.getOfflinePlayer(args[1]);
                setEliminated(target.getUniqueId(), false);
                int hearts = Math.max(minHearts(), getConfig().getInt("starting-hearts", 10) / 2 + 1);
                setHearts(target.getUniqueId(), hearts);
                Player online = target.getPlayer();
                if (online != null) {
                    online.setGameMode(GameMode.SURVIVAL);
                    applyHearts(online);
                }
                sender.sendMessage(msg("revive-ok", "%player%", args[1]));
            }

            case "set" -> {
                if (!sender.hasPermission("lifesteal.admin")) {
                    sender.sendMessage(msg("no-permission"));
                    return true;
                }
                if (args.length < 3) {
                    say(sender, "&e/lifesteal set <joueur> <cœurs>");
                    return true;
                }
                OfflinePlayer target = Bukkit.getOfflinePlayer(args[1]);
                try {
                    int hearts = Math.min(Math.max(Integer.parseInt(args[2]), minHearts()), maxHearts());
                    setHearts(target.getUniqueId(), hearts);
                    Player online = target.getPlayer();
                    if (online != null) applyHearts(online);
                    say(sender, "&a" + args[1] + " a maintenant " + hearts + " cœurs.");
                } catch (NumberFormatException ex) {
                    say(sender, "&cNombre invalide.");
                }
            }

            case "give" -> {
                if (!sender.hasPermission("lifesteal.admin")) {
                    sender.sendMessage(msg("no-permission"));
                    return true;
                }
                if (args.length < 2) {
                    say(sender, "&e/lifesteal give <joueur> [quantité]");
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    say(sender, "&cJoueur hors ligne.");
                    return true;
                }
                int n = 1;
                if (args.length > 2) {
                    try {
                        n = Math.max(1, Integer.parseInt(args[2]));
                    } catch (NumberFormatException ex) {
                        say(sender, "&cNombre invalide.");
                        return true;
                    }
                }
                target.getInventory().addItem(createHeartItem(n)).values()
                        .forEach(rest -> target.getWorld().dropItemNaturally(target.getLocation(), rest));
                say(sender, "&aCœur(s) donné(s) à " + target.getName() + ".");
            }

            case "reload" -> {
                if (!sender.hasPermission("lifesteal.admin")) {
                    sender.sendMessage(msg("no-permission"));
                    return true;
                }
                reloadConfig();
                trimEffects.shutdown();
                trimEffects.load();
                say(sender, "&aConfiguration rechargée.");
            }

            default -> say(sender, "&e/lifesteal <withdraw|revive|set|give|reload>");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length == 1) {
            return List.of("withdraw", "revive", "set", "give", "reload");
        }
        if (args.length == 2) {
            String sub = args[0].toLowerCase();
            if (sub.equals("revive") || sub.equals("set") || sub.equals("give")) {
                return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
            }
        }
        return List.of();
    }
}
