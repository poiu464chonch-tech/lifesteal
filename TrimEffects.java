package fr.exemple.lifesteal;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Effets infinis (vitesse, résistance, force) pour les joueurs qui portent
 * un set complet (4 pièces) avec le même motif de trim.
 * - Un seul effet infini géré par le plugin à la fois.
 * - Niveau II si assez de pièces sont en matériau rare, sinon niveau I.
 * - Supprime les recettes de duplication des modèles de trims.
 */
public class TrimEffects {

    private final LifestealPlugin plugin;
    private final Map<String, PotionEffectType> patternEffects = new HashMap<>();
    private final Set<PotionEffectType> managed = new HashSet<>();
    private final Set<String> level2Materials = new HashSet<>();
    private int level2MinPieces = 4;
    private BukkitTask task;

    public TrimEffects(LifestealPlugin plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------
    // Chargement / arrêt
    // ------------------------------------------------------------

    public void load() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        patternEffects.clear();
        managed.clear();
        level2Materials.clear();

        ConfigurationSection root = plugin.getConfig().getConfigurationSection("trim-effects");
        if (root == null) return;

        if (root.getBoolean("block-trim-duplication", true)) {
            removeDuplicationRecipes();
        }
        if (!root.getBoolean("enabled", true)) return;

        level2MinPieces = Math.min(4, Math.max(1, root.getInt("level2-min-pieces", 4)));

        for (String material : root.getStringList("level2-materials")) {
            level2Materials.add(material.toLowerCase(Locale.ROOT));
        }

        ConfigurationSection tiers = root.getConfigurationSection("tiers");
        if (tiers != null) {
            for (String effectName : tiers.getKeys(false)) {
                NamespacedKey effectKey = NamespacedKey.fromString("minecraft:" + effectName.toLowerCase(Locale.ROOT));
                PotionEffectType type = effectKey == null ? null : Registry.POTION_EFFECT_TYPE.get(effectKey);
                if (type == null) {
                    plugin.getLogger().warning("Effet inconnu dans tiers : " + effectName);
                    continue;
                }
                managed.add(type);
                for (String pattern : tiers.getStringList(effectName)) {
                    patternEffects.put(pattern.toLowerCase(Locale.ROOT), type);
                }
            }
        }

        int interval = Math.max(10, root.getInt("check-interval-ticks", 20));
        if (!patternEffects.isEmpty()) {
            task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, interval);
        }
        plugin.getLogger().info(patternEffects.size() + " motif(s) de trim chargé(s).");
    }

    /** Arrête la tâche et retire les effets infinis donnés par le plugin. */
    public void shutdown() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            for (PotionEffectType type : managed) {
                PotionEffect current = p.getPotionEffect(type);
                if (current != null && current.hasInfiniteDuration()) {
                    p.removePotionEffect(type);
                }
            }
        }
    }

    // ------------------------------------------------------------
    // Suppression des recettes de duplication
    // ------------------------------------------------------------

    private void removeDuplicationRecipes() {
        List<NamespacedKey> toRemove = new ArrayList<>();
        Iterator<Recipe> it = Bukkit.recipeIterator();
        while (it.hasNext()) {
            Recipe recipe = it.next();
            if (recipe instanceof Keyed keyed
                    && recipe.getResult().getType().name().endsWith("_ARMOR_TRIM_SMITHING_TEMPLATE")) {
                toRemove.add(keyed.getKey());
            }
        }
        for (NamespacedKey key : toRemove) {
            Bukkit.removeRecipe(key);
        }
        plugin.getLogger().info(toRemove.size() + " recette(s) de duplication de trims supprimée(s).");
    }

    // ------------------------------------------------------------
    // Boucle principale
    // ------------------------------------------------------------

    private ArmorTrim trimOf(ItemStack piece) {
        if (piece == null || !(piece.getItemMeta() instanceof ArmorMeta meta)) return null;
        return meta.getTrim();
    }

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            PotionEffectType desired = null;
            int amplifier = 0;

            if (p.getGameMode() != GameMode.SPECTATOR) {
                ItemStack[] armor = p.getInventory().getArmorContents();
                String pattern = null;
                int level2Count = 0;
                boolean complete = armor.length == 4;

                if (complete) {
                    for (ItemStack piece : armor) {
                        ArmorTrim trim = trimOf(piece);
                        if (trim == null) { complete = false; break; }

                        NamespacedKey patternKey = Registry.TRIM_PATTERN.getKey(trim.getPattern());
                        NamespacedKey materialKey = Registry.TRIM_MATERIAL.getKey(trim.getMaterial());
                        if (patternKey == null || materialKey == null) { complete = false; break; }

                        String name = patternKey.getKey();
                        if (pattern == null) {
                            pattern = name;
                        } else if (!pattern.equals(name)) {
                            complete = false;
                            break;
                        }
                        if (level2Materials.contains(materialKey.getKey())) level2Count++;
                    }
                }

                if (complete && pattern != null) {
                    desired = patternEffects.get(pattern);
                    amplifier = level2Count >= level2MinPieces ? 1 : 0;
                }
            }

            apply(p, desired, amplifier);
        }
    }

    /** Applique l'effet voulu en infini et retire les autres effets infinis gérés. */
    private void apply(Player p, PotionEffectType desired, int amplifier) {
        for (PotionEffectType type : managed) {
            PotionEffect current = p.getPotionEffect(type);
            if (type.equals(desired)) {
                if (current == null || !current.hasInfiniteDuration() || current.getAmplifier() != amplifier) {
                    // ambiant = true, particules = false, icône = true
                    p.addPotionEffect(new PotionEffect(type, PotionEffect.INFINITE_DURATION, amplifier, true, false, true));
                }
            } else if (current != null && current.hasInfiniteDuration()) {
                p.removePotionEffect(type);
            }
        }
    }
}
