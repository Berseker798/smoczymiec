package pl.ziomek.fireballplugin;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.DragonFireball;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public class DragonSwordManager implements CommandExecutor, Listener {
    private static final String SWORD_NAME = "Smoczy Miecz";
    private static final String USE_PERMISSION = "dragonfireball.use";
    private static final long FIREBALL_COOLDOWN_MILLIS = 3_500L;
    private static final int CLOUD_DAMAGE_INTERVAL_TICKS = 20;
    private static final double CLOUD_DAMAGE = 2.78D;
    private static final double MIN_CLOUD_DAMAGE = 1.0D;
    private static final double CLOUD_SEARCH_RADIUS = 4.0D;
    private static final byte MARKER_VALUE = 1;

    private final JavaPlugin plugin;
    private final NamespacedKey swordKey;
    private final NamespacedKey fireballKey;
    private final Map<UUID, UUID> customFireballs = new HashMap<>();
    private final Map<UUID, Long> lastUseMillis = new HashMap<>();
    private final Map<UUID, BukkitTask> cloudDamageTasks = new HashMap<>();

    public DragonSwordManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.swordKey = new NamespacedKey(plugin, "dragon_sword");
        this.fireballKey = new NamespacedKey(plugin, "dragon_fireball");
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args
    ) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Tylko gracz moze podniesc ten miecz!");
            return true;
        }

        if (!player.isOp()) {
            player.sendMessage(Component.text("Brak uprawnien do wladania ta magia!", NamedTextColor.RED));
            return true;
        }

        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(createDragonSword());
        leftovers.values().forEach(leftover -> player.getWorld().dropItemNaturally(player.getLocation(), leftover));

        player.sendMessage(Component.text("Otrzymales potezny ", NamedTextColor.GREEN)
                .append(Component.text(SWORD_NAME, NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD)));
        return true;
    }

    @EventHandler
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !isRightClick(event.getAction())) {
            return;
        }

        Player player = event.getPlayer();
        ItemStack item = event.getItem();
        if (!isDragonSword(item)) {
            return;
        }

        event.setCancelled(true);
        if (!player.hasPermission(USE_PERMISSION)) {
            player.sendActionBar(Component.text("Miecz odrzuca twoja dlon.", NamedTextColor.RED));
            return;
        }

        long cooldownLeft = getCooldownLeftMillis(player);
        if (cooldownLeft > 0) {
            player.sendActionBar(Component.text("Smoczy oddech za " + formatSeconds(cooldownLeft) + " s.", NamedTextColor.RED));
            return;
        }

        try {
            DragonFireball fireball = player.launchProjectile(DragonFireball.class);
            Vector direction = player.getLocation().getDirection().normalize().multiply(1.8D);
            fireball.setVelocity(direction);
            fireball.setYield(3.5F);
            fireball.setIsIncendiary(false);
            fireball.getPersistentDataContainer().set(fireballKey, PersistentDataType.BYTE, MARKER_VALUE);

            customFireballs.put(fireball.getUniqueId(), player.getUniqueId());
            lastUseMillis.put(player.getUniqueId(), System.currentTimeMillis());
            player.sendActionBar(Component.text("Smoczy oddech!", NamedTextColor.LIGHT_PURPLE));
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("Nie udalo sie wystrzelic smoczej kuli: " + exception.getMessage());
            player.sendActionBar(Component.text("Magia miecza zgasla na moment.", NamedTextColor.RED));
        }
    }

    @EventHandler
    public void onFireballHit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof DragonFireball fireball) || !isCustomFireball(fireball)) {
            return;
        }

        UUID fireballId = fireball.getUniqueId();
        UUID shooterId = customFireballs.remove(fireballId);
        Location hitLocation = fireball.getLocation().clone();

        new BukkitRunnable() {
            @Override
            public void run() {
                try {
                    AreaEffectCloud cloud = findNearestDragonCloud(hitLocation);
                    if (cloud != null) {
                        prepareCloud(cloud);
                        startCloudDamage(cloud, shooterId);
                    }
                } catch (RuntimeException exception) {
                    plugin.getLogger().warning("Blad obslugi smoczego oddechu: " + exception.getMessage());
                }
            }
        }.runTaskLater(plugin, 1L);
    }

    public void cleanup() {
        cloudDamageTasks.values().forEach(BukkitTask::cancel);
        cloudDamageTasks.clear();
        customFireballs.clear();
        lastUseMillis.clear();
    }

    private ItemStack createDragonSword() {
        ItemStack item = new ItemStack(Material.NETHERITE_SWORD);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) {
            return item;
        }

        meta.displayName(Component.text(SWORD_NAME, NamedTextColor.LIGHT_PURPLE, TextDecoration.BOLD));
        meta.lore(List.of(
                Component.text("PPM: smoczy oddech Endu", NamedTextColor.DARK_PURPLE),
                Component.text("Cooldown: 3.5 sekundy", NamedTextColor.GRAY)
        ));
        meta.addEnchant(Enchantment.SHARPNESS, 5, true);
        meta.addEnchant(Enchantment.UNBREAKING, 3, true);
        meta.addEnchant(Enchantment.LOOTING, 4, true);
        meta.addEnchant(Enchantment.MENDING, 1, true);
        meta.addEnchant(Enchantment.FIRE_ASPECT, 3, true);
        meta.setUnbreakable(true);
        meta.addItemFlags(ItemFlag.HIDE_UNBREAKABLE);
        meta.getPersistentDataContainer().set(swordKey, PersistentDataType.BYTE, MARKER_VALUE);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isDragonSword(ItemStack item) {
        if (item == null || item.getType() != Material.NETHERITE_SWORD || !item.hasItemMeta()) {
            return false;
        }

        ItemMeta meta = item.getItemMeta();
        return meta != null && hasMarker(meta.getPersistentDataContainer(), swordKey);
    }

    private boolean isCustomFireball(DragonFireball fireball) {
        return customFireballs.containsKey(fireball.getUniqueId())
                || hasMarker(fireball.getPersistentDataContainer(), fireballKey);
    }

    private boolean hasMarker(PersistentDataContainer container, NamespacedKey key) {
        Byte value = container.get(key, PersistentDataType.BYTE);
        return value != null && value == MARKER_VALUE;
    }

    private boolean isRightClick(Action action) {
        return action == Action.RIGHT_CLICK_AIR || action == Action.RIGHT_CLICK_BLOCK;
    }

    private long getCooldownLeftMillis(Player player) {
        long lastUse = lastUseMillis.getOrDefault(player.getUniqueId(), 0L);
        long elapsed = System.currentTimeMillis() - lastUse;
        return Math.max(0L, FIREBALL_COOLDOWN_MILLIS - elapsed);
    }

    private String formatSeconds(long millis) {
        return String.format(Locale.US, "%.1f", millis / 1000.0D);
    }

    private AreaEffectCloud findNearestDragonCloud(Location hitLocation) {
        World world = hitLocation.getWorld();
        if (world == null) {
            return null;
        }

        AreaEffectCloud nearestCloud = null;
        double nearestDistance = Double.MAX_VALUE;
        for (Entity entity : world.getNearbyEntities(hitLocation, CLOUD_SEARCH_RADIUS, CLOUD_SEARCH_RADIUS, CLOUD_SEARCH_RADIUS)) {
            if (!(entity instanceof AreaEffectCloud cloud)) {
                continue;
            }

            double distance = cloud.getLocation().distanceSquared(hitLocation);
            if (distance < nearestDistance) {
                nearestCloud = cloud;
                nearestDistance = distance;
            }
        }
        return nearestCloud;
    }

    private void prepareCloud(AreaEffectCloud cloud) {
        cloud.clearCustomEffects();
        cloud.setColor(Color.fromRGB(190, 66, 255));
    }

    private void startCloudDamage(AreaEffectCloud cloud, UUID shooterId) {
        UUID cloudId = cloud.getUniqueId();
        BukkitTask oldTask = cloudDamageTasks.remove(cloudId);
        if (oldTask != null) {
            oldTask.cancel();
        }

        BukkitRunnable runnable = new BukkitRunnable() {
            @Override
            public void run() {
                try {
                    if (!cloud.isValid() || cloud.isDead() || cloud.getTicksLived() >= cloud.getDuration()) {
                        stopCloudTask(cloudId, this);
                        return;
                    }

                    damagePlayersInsideCloud(cloud, shooterId);
                } catch (RuntimeException exception) {
                    plugin.getLogger().warning("Przerwano task smoczego oddechu: " + exception.getMessage());
                    stopCloudTask(cloudId, this);
                }
            }
        };

        BukkitTask task = runnable.runTaskTimer(plugin, 0L, CLOUD_DAMAGE_INTERVAL_TICKS);
        cloudDamageTasks.put(cloudId, task);
    }

    private void stopCloudTask(UUID cloudId, BukkitRunnable runnable) {
        cloudDamageTasks.remove(cloudId);
        runnable.cancel();
    }

    private void damagePlayersInsideCloud(AreaEffectCloud cloud, UUID shooterId) {
        double radius = Math.max(0.1D, cloud.getRadius());
        double radiusSquared = radius * radius;
        Location cloudLocation = cloud.getLocation();
        Player shooter = shooterId == null ? null : Bukkit.getPlayer(shooterId);

        for (Entity nearby : cloud.getWorld().getNearbyEntities(cloudLocation, radius, radius, radius)) {
            if (!(nearby instanceof Player target) || target.getUniqueId().equals(shooterId)) {
                continue;
            }

            if (target.getGameMode() == GameMode.CREATIVE || target.getGameMode() == GameMode.SPECTATOR) {
                continue;
            }

            if (target.getLocation().distanceSquared(cloudLocation) > radiusSquared) {
                continue;
            }

            double damage = calculateCloudDamage(target);
            if (shooter != null && shooter.isOnline()) {
                target.damage(damage, shooter);
            } else {
                target.damage(damage);
            }
        }
    }

    private double calculateCloudDamage(Player player) {
        int protectionLevel = 0;
        for (ItemStack armorPiece : player.getInventory().getArmorContents()) {
            if (armorPiece != null) {
                protectionLevel += armorPiece.getEnchantmentLevel(Enchantment.PROTECTION);
            }
        }

        double reduction = Math.min(0.80D, protectionLevel * 0.04D);
        return Math.max(MIN_CLOUD_DAMAGE, CLOUD_DAMAGE * (1.0D - reduction));
    }
}
