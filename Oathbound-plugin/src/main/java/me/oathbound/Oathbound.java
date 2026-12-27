package me.oathbound;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

public class Oathbound extends JavaPlugin implements Listener {
    enum Oath {
        HUNTER("Mark Prey"), WARDEN("Bulwark"), PHANTOM("Shroud"), GAMBLER("Double or Nothing"), REAVER("Siphon");
        final String ability;
        Oath(String ability) { this.ability = ability; }
    }

    private File file;
    private YamlConfiguration data;
    private NamespacedKey itemKey;
    private final Map<UUID, Long> cooldown = new HashMap<>(), until = new HashMap<>();
    private final Map<UUID, UUID> prey = new HashMap<>();
    private final Set<UUID> hidden = new HashSet<>(), wager = new HashSet<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        file = new File(getDataFolder(), "data.yml");
        data = YamlConfiguration.loadConfiguration(file);
        itemKey = new NamespacedKey(this, "item");
        getServer().getPluginManager().registerEvents(this, this);
        recipe("stone");
        recipe("hammer");
        getServer().getScheduler().runTaskTimer(this, this::tick, 20L, 10L);
    }

    @Override
    public void onDisable() {
        Bukkit.getOnlinePlayers().forEach(p -> { end(p); eggHearts(p, false); });
        save();
    }

    private void save() {
        try { data.save(file); }
        catch (IOException e) { getLogger().warning("Could not save data.yml: " + e.getMessage()); }
    }

    private double num(Oath o, String key) { return getConfig().getDouble("abilities." + o.name().toLowerCase() + "." + key); }
    private Oath oath(Player p) {
        String s = data.getString(p.getUniqueId() + ".oath");
        return s == null ? null : Oath.valueOf(s);
    }
    private int marks(Player p) { return data.getInt(p.getUniqueId() + ".marks"); }
    private boolean rank2(Player p) { return marks(p) >= getConfig().getInt("rank2-marks"); }
    private boolean trusts(Player p, Entity other) {
        return data.getStringList(p.getUniqueId() + ".trusted").contains(other.getUniqueId().toString());
    }
    private boolean active(Player p, Oath o) {
        return oath(p) == o && until.getOrDefault(p.getUniqueId(), 0L) > System.currentTimeMillis();
    }

    private void choose(Player p, Oath o) {
        end(p);
        data.set(p.getUniqueId() + ".oath", o.name());
        save();
        p.sendMessage(Component.text("You swore the " + o.name() + " oath. Press F for " + o.ability + ".", NamedTextColor.GOLD));
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
    }

    private void roll(Player p) {
        List<Oath> options = new ArrayList<>(List.of(Oath.values()));
        options.remove(oath(p));
        choose(p, options.get(ThreadLocalRandom.current().nextInt(options.size())));
    }

    private ItemStack item(String id) {
        boolean hammer = id.equals("hammer");
        ItemStack item = new ItemStack(hammer ? Material.MACE : Material.ECHO_SHARD);
        ItemMeta m = item.getItemMeta();
        m.displayName(Component.text(hammer ? "Oathbreaker" : "Oath Stone", NamedTextColor.LIGHT_PURPLE));
        m.lore(List.of(Component.text(hammer ? "Shorter cooldowns. Kills give an extra Mark."
                : "Right-click to swear a new oath", NamedTextColor.GRAY)));
        if (getConfig().getBoolean("use-resource-pack")) m.setItemModel(new NamespacedKey("oathbound", id));
        m.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, id);
        item.setItemMeta(m);
        return item;
    }

    private String id(ItemStack i) {
        return i == null || !i.hasItemMeta() ? null
                : i.getItemMeta().getPersistentDataContainer().get(itemKey, PersistentDataType.STRING);
    }

    private boolean holdingHammer(Player p) { return "hammer".equals(id(p.getInventory().getItemInMainHand())); }

    private boolean hasEgg(Player p) {
        return p.getInventory().contains(Material.DRAGON_EGG) || p.getItemOnCursor().getType() == Material.DRAGON_EGG;
    }

    // Extra hearts while the Dragon Egg is carried, gone as soon as it leaves
    private void eggHearts(Player p, boolean has) {
        AttributeInstance hp = p.getAttribute(Attribute.MAX_HEALTH);
        NamespacedKey key = new NamespacedKey(this, "egg");
        AttributeModifier current = hp.getModifier(key);
        double extra = has ? getConfig().getDouble("egg-hearts") * 2 - 20 : 0;
        if ((current == null ? 0 : current.getAmount()) == extra) return;
        if (current != null) hp.removeModifier(key);
        if (extra != 0) hp.addModifier(new AttributeModifier(key, extra, AttributeModifier.Operation.ADD_NUMBER));
        if (p.getHealth() > hp.getValue()) p.setHealth(hp.getValue());
    }

    private void recipe(String id) {
        List<String> cells = getConfig().getStringList("recipes." + id);
        if (cells.size() != 9) return;
        ShapedRecipe r = new ShapedRecipe(new NamespacedKey(this, id), item(id));
        String[] shape = new String[3];
        for (int row = 0; row < 3; row++) {
            StringBuilder b = new StringBuilder();
            for (int col = 0; col < 3; col++) b.append(cells.get(row * 3 + col).isEmpty() ? ' ' : (char) ('a' + row * 3 + col));
            shape[row] = b.toString();
        }
        r.shape(shape);
        for (int i = 0; i < 9; i++) {
            Material m = Material.matchMaterial(cells.get(i));
            if (m != null) r.setIngredient((char) ('a' + i), m);
        }
        Bukkit.addRecipe(r);
    }

    private void cast(Player p) {
        Oath o = oath(p);
        long now = System.currentTimeMillis();
        if (o == null || p.isDead() || p.getGameMode() == GameMode.SPECTATOR || cooldown.getOrDefault(p.getUniqueId(), 0L) > now) return;
        double time = num(o, "duration") * (rank2(p) ? getConfig().getDouble("rank2-duration") : 1);
        int ticks = (int) (time * 20);
        switch (o) {
            case HUNTER -> {
                Entity t = p.getTargetEntity((int) num(o, "range"));
                if (!(t instanceof LivingEntity l) || trusts(p, t)) { p.sendMessage("No target."); return; }
                l.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, ticks, 0));
                prey.put(p.getUniqueId(), l.getUniqueId());
                p.playSound(p.getLocation(), Sound.ENTITY_ARROW_HIT_PLAYER, 1f, 0.6f);
            }
            case WARDEN -> {
                p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, ticks, (int) num(o, "resistance-level") - 1));
                double r = num(o, "radius");
                for (Entity e : p.getNearbyEntities(r, r, r))
                    if (e instanceof LivingEntity && !(e instanceof ArmorStand) && !trusts(p, e)) {
                        var away = e.getLocation().toVector().subtract(p.getLocation().toVector()).setY(0);
                        if (away.lengthSquared() > 0.01) e.setVelocity(away.normalize().multiply(num(o, "knockback")).setY(0.5));
                    }
                p.getWorld().playSound(p.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1f, 0.6f);
            }
            case PHANTOM -> {
                hidden.add(p.getUniqueId());
                Bukkit.getOnlinePlayers().forEach(v -> v.hidePlayer(this, p));
                p.playSound(p.getLocation(), Sound.ENTITY_ILLUSIONER_MIRROR_MOVE, 1f, 1f);
            }
            case GAMBLER -> {
                wager.add(p.getUniqueId());
                p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1f, 1.5f);
            }
            case REAVER -> p.playSound(p.getLocation(), Sound.ENTITY_WITHER_AMBIENT, 0.5f, 1.5f);
        }
        until.put(p.getUniqueId(), now + (long) (time * 1000));
        double cd = num(o, "cooldown") * (rank2(p) ? getConfig().getDouble("rank2-cooldown") : 1)
                * (holdingHammer(p) ? getConfig().getDouble("hammer-cooldown") : 1)
                * (hasEgg(p) ? getConfig().getDouble("egg-cooldown") : 1);
        cooldown.put(p.getUniqueId(), now + (long) (cd * 1000));
    }

    // HUD, plus ending timed effects
    private void tick() {
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!p.isDead()) eggHearts(p, hasEgg(p));
            UUID u = p.getUniqueId();
            Oath o = oath(p);
            if (o == null) continue;
            boolean on = until.getOrDefault(u, 0L) > now;
            if (!on && hidden.contains(u)) reveal(p);
            if (!on && wager.remove(u) && !p.isDead()) {
                p.setHealth(Math.max(1, p.getHealth() - num(o, "penalty")));
                p.sendMessage(Component.text("You lost the wager.", NamedTextColor.RED));
            }
            long left = (cooldown.getOrDefault(u, 0L) - now + 999) / 1000;
            String icon = getConfig().getBoolean("use-resource-pack") ? String.valueOf((char) (0xE001 + o.ordinal())) + " " : "";
            p.sendActionBar(Component.text(icon, NamedTextColor.WHITE).append(Component.text(o.ability + (rank2(p) ? " II" : "") + ": " + (on ? "ACTIVE" : left > 0 ? left + "s" : "READY")
                    + " | Marks: " + marks(p), on ? NamedTextColor.GREEN : NamedTextColor.LIGHT_PURPLE)));
        }
    }

    private void reveal(Player p) {
        hidden.remove(p.getUniqueId());
        Bukkit.getOnlinePlayers().forEach(v -> v.showPlayer(this, p));
    }

    private void end(Player p) {
        if (hidden.contains(p.getUniqueId())) reveal(p);
        until.remove(p.getUniqueId());
        wager.remove(p.getUniqueId());
        prey.remove(p.getUniqueId());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        for (Player o : Bukkit.getOnlinePlayers()) if (hidden.contains(o.getUniqueId())) p.hidePlayer(this, o);
        p.discoverRecipe(new NamespacedKey(this, "stone"));
        p.discoverRecipe(new NamespacedKey(this, "hammer"));
        if (oath(p) == null) roll(p);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { end(e.getPlayer()); }

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent e) {
        if (e.getPlayer().isSneaking()) return; // sneak+F still swaps hands
        e.setCancelled(true);
        cast(e.getPlayer());
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if ((e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) || !"stone".equals(id(e.getItem()))) return;
        e.setCancelled(true);
        e.getItem().setAmount(e.getItem().getAmount() - 1);
        roll(e.getPlayer());
    }

    @EventHandler
    public void onCraft(PrepareItemCraftEvent e) {
        for (ItemStack i : e.getInventory().getMatrix())
            if (id(i) != null) { e.getInventory().setResult(null); return; }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void onHit(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Arrow arrow && arrow.getShooter() instanceof Player s && oath(s) == Oath.HUNTER)
            e.setDamage(e.getDamage() * (1 + num(Oath.HUNTER, "passive-arrow")));
        Entity src = e.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Entity s ? s : e.getDamager();
        if (!(src instanceof Player a)) return;
        if (active(a, Oath.HUNTER) && e.getEntity().getUniqueId().equals(prey.get(a.getUniqueId())))
            e.setDamage(e.getDamage() * (1 + num(Oath.HUNTER, "bonus")));
        if (e.getDamager() != a) return;
        if (oath(a) == Oath.GAMBLER) {
            if (wager.remove(a.getUniqueId())) e.setDamage(e.getDamage() * num(Oath.GAMBLER, "wager-multiplier"));
            else if (ThreadLocalRandom.current().nextDouble() < num(Oath.GAMBLER, "passive-chance")) e.setDamage(e.getDamage() * num(Oath.GAMBLER, "crit-multiplier"));
        }
        if (active(a, Oath.REAVER)) heal(a, e.getFinalDamage() * num(Oath.REAVER, "lifesteal"));
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        if (oath(p) == Oath.WARDEN) e.setDamage(e.getDamage() * (1 - num(Oath.WARDEN, "passive-reduction")));
        if (oath(p) == Oath.PHANTOM && e.getCause() == EntityDamageEvent.DamageCause.FALL) e.setCancelled(true);
    }

    private void heal(Player p, double amount) {
        if (!p.isDead()) p.setHealth(Math.min(p.getAttribute(Attribute.MAX_HEALTH).getValue(), p.getHealth() + amount));
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player v = e.getPlayer();
        end(v);
        if (!(e.getDamageSource().getCausingEntity() instanceof Player k) || k.equals(v)) return;
        String path = "heads." + k.getUniqueId() + "_" + v.getUniqueId();
        long now = System.currentTimeMillis();
        // One cooldown for both the head and the Mark, so alts can't be farmed
        if (now < data.getLong(path)) return;
        data.set(path, now + getConfig().getLong("head-cooldown-minutes") * 60_000L);
        if (marks(v) > 0) data.set(v.getUniqueId() + ".marks", marks(v) - 1);
        data.set(k.getUniqueId() + ".marks", marks(k) + (holdingHammer(k) ? 2 : 1));
        save();
        if (oath(k) == Oath.REAVER) heal(k, num(Oath.REAVER, "passive-heal"));
        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        SkullMeta m = (SkullMeta) head.getItemMeta();
        m.setPlayerProfile(v.getPlayerProfile());
        head.setItemMeta(m);
        e.getDrops().add(head);
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String cmd = c.getName();
        if (cmd.equals("oath") && a.length == 1 && a[0].equals("reload") && s.hasPermission("oathbound.admin")) {
            reloadConfig();
            s.sendMessage("Oathbound config reloaded.");
            return true;
        }
        if (cmd.equals("oath") && a.length >= 2 && s.hasPermission("oathbound.admin")) {
            Player t = Bukkit.getPlayerExact(a[1]);
            if (t == null) { s.sendMessage("Player not found."); return true; }
            try {
                switch (a[0]) {
                    case "set" -> choose(t, Oath.valueOf(a[2].toUpperCase()));
                    case "hammer", "stone" -> t.getInventory().addItem(item(a[0]));
                    case "marks" -> { data.set(t.getUniqueId() + ".marks", Math.max(0, Integer.parseInt(a[2]))); save(); }
                    case "resetcd" -> cooldown.remove(t.getUniqueId());
                    default -> { return false; }
                }
            } catch (RuntimeException ex) { return false; }
            return true;
        }
        if (!(s instanceof Player p)) return true;
        if (cmd.equals("cast")) cast(p);
        else if (cmd.equals("oath")) p.sendMessage("Oath: " + oath(p) + " | Marks: " + marks(p));
        else {
            OfflinePlayer t = a.length == 1 ? Bukkit.getOfflinePlayerIfCached(a[0]) : null;
            if (t == null) return false;
            List<String> list = new ArrayList<>(data.getStringList(p.getUniqueId() + ".trusted"));
            list.remove(t.getUniqueId().toString());
            if (cmd.equals("trust")) list.add(t.getUniqueId().toString());
            data.set(p.getUniqueId() + ".trusted", list);
            save();
            p.sendMessage((cmd.equals("trust") ? "Trusted " : "Untrusted ") + a[0]);
        }
        return true;
    }
}
