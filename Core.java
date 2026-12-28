package me.buildlord;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class Core extends JavaPlugin implements Listener {
    private static final Set<Material> FLOOR = Set.of(Material.TNT, Material.SAND, Material.RED_SAND, Material.GRAVEL);
    private final Map<String, Game> games = new HashMap<>();

    private static final class Game {
        final Set<UUID> players = new HashSet<>();
        final Map<Block, BlockData> broken = new HashMap<>();
        final Set<Block> pending = new HashSet<>();
        boolean running;
        int countdown = 10;
    }

    @Override public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::second, 20, 20);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1, 1);
    }

    @Override public void onDisable() {
        for (Game g : games.values()) {
            for (UUID id : g.players) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) restore(p);
            }
            g.broken.forEach((b, d) -> b.setBlockData(d, false));
        }
        games.clear();
    }

    @Override public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!(s instanceof Player p)) return true;
        switch (c.getName()) {
            case "language" -> {
                if (a.length != 1 || !(a[0].equalsIgnoreCase("Turkish") || a[0].equalsIgnoreCase("English")))
                    return msg(p, "/language <English|Turkish>");
                getConfig().set("lang." + p.getUniqueId(), a[0].toLowerCase(Locale.ROOT));
                saveConfig();
                help(p);
            }
            case "join" -> {
                if (a.length == 1) join(p, a[0].toLowerCase(Locale.ROOT));
                else msg(p, "/join <arena>");
            }
            case "leave" -> leave(p);
            case "bl" -> admin(p, a);
        }
        return true;
    }

    private void admin(Player p, String[] a) {
        if (a.length == 1 && a[0].equalsIgnoreCase("setlobby")) {
            getConfig().set("lobby", write(p.getLocation()));
            msg(p, "Lobby saved.");
        } else if (a.length == 1 && a[0].equalsIgnoreCase("setmoney")) {
            ItemStack item = p.getInventory().getItemInMainHand().clone();
            if (item.getType().isAir()) { msg(p, "Hold the money item."); return; }
            item.setAmount(1);
            getConfig().set("money", item);
            msg(p, "Money item saved.");
        } else if (a.length == 2 && a[0].equalsIgnoreCase("setarena") && a[1].matches("[A-Za-z0-9_]+")) {
            String name = a[1].toLowerCase(Locale.ROOT);
            if (games.containsKey(name)) { msg(p, "Arena is in use."); return; }
            getConfig().set("arenas." + name, write(p.getLocation()));
            msg(p, "Arena saved: " + name);
        } else {
            msg(p, "/bl setlobby | setmoney | setarena <name>");
            return;
        }
        saveConfig();
    }

    private void join(Player p, String name) {
        Location spawn = read(getConfig().getString("arenas." + name));
        if (spawn == null || read(getConfig().getString("lobby")) == null) { msg(p, "Arena or lobby is not set."); return; }
        if (gameOf(p) != null || p.isDead()) { msg(p, "You cannot join now."); return; }
        Game g = games.computeIfAbsent(name, k -> new Game());
        if (g.running) { msg(p, "Game already started."); return; }
        p.closeInventory();
        p.leaveVehicle();
        String key = "saved." + p.getUniqueId();
        getConfig().set(key + ".inv", Arrays.asList(p.getInventory().getContents()));
        getConfig().set(key + ".mode", p.getGameMode().name());
        saveConfig();
        p.getInventory().clear();
        p.setGameMode(GameMode.ADVENTURE);
        p.teleport(spawn);
        g.players.add(p.getUniqueId());
        msg(p, "Joined " + name + ". At least 2 players needed.");
    }

    private void restore(Player p) {
        String key = "saved." + p.getUniqueId();
        List<?> inv = getConfig().getList(key + ".inv");
        if (inv == null) return;
        p.getInventory().setContents(inv.toArray(new ItemStack[0]));
        p.setGameMode(GameMode.valueOf(getConfig().getString(key + ".mode", "SURVIVAL")));
        p.setFallDistance(0);
        Location lobby = read(getConfig().getString("lobby"));
        if (lobby != null) p.teleport(lobby);
        getConfig().set(key, null);
        saveConfig();
    }

    private Game gameOf(Player p) {
        for (Game g : games.values()) if (g.players.contains(p.getUniqueId())) return g;
        return null;
    }

    private void leave(Player p) {
        Game g = gameOf(p);
        if (g == null) return;
        g.players.remove(p.getUniqueId());
        restore(p);
    }

    private void second() {
        games.forEach((name, g) -> {
            if (g.running) return;
            if (g.players.size() < 2) { g.countdown = 10; return; }
            g.running = g.countdown-- <= 0;
            Location spawn = read(getConfig().getString("arenas." + name));
            for (UUID id : g.players) {
                Player p = Bukkit.getPlayer(id);
                if (p == null) continue;
                if (g.running) p.teleport(spawn);
                p.sendActionBar(net.kyori.adventure.text.Component.text(g.running ? "GO!" : "Starting in " + (g.countdown + 1)));
            }
        });
    }

    private void tick() {
        Iterator<Map.Entry<String, Game>> it = games.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Game> e = it.next();
            Game g = e.getValue();
            Location spawn = read(getConfig().getString("arenas." + e.getKey()));
            for (UUID id : List.copyOf(g.players)) {
                Player p = Bukkit.getPlayer(id);
                if (p == null || spawn == null) { g.players.remove(id); continue; }
                Location l = p.getLocation();
                if (l.getWorld() != spawn.getWorld() || l.getY() < spawn.getY() - 15) {
                    if (g.running) { leave(p); msg(p, "You lost."); }
                    else p.teleport(spawn);
                } else if (g.running) {
                    for (double x : new double[]{-0.3, 0.3})
                        for (double z : new double[]{-0.3, 0.3})
                            crumble(g, l.clone().add(x, -0.1, z).getBlock());
                }
            }
            if (g.running && g.players.size() <= 1) {
                for (UUID id : List.copyOf(g.players)) {
                    Player p = Bukkit.getPlayer(id);
                    g.players.remove(id);
                    if (p != null) { restore(p); reward(p); }
                }
            }
            if (g.players.isEmpty()) {
                g.broken.forEach((b, d) -> b.setBlockData(d, false));
                it.remove();
            }
        }
    }

    private void crumble(Game g, Block b) {
        if (!FLOOR.contains(b.getType()) || !g.pending.add(b)) return;
        getServer().getScheduler().runTaskLater(this, () -> {
            if (!games.containsValue(g) || !FLOOR.contains(b.getType())) return;
            g.broken.put(b, b.getBlockData());
            b.setType(Material.AIR, false);
        }, 8);
    }

    private void reward(Player p) {
        String key = "points." + p.getUniqueId();
        int points = getConfig().getInt(key) + 10;
        getConfig().set(key, points);
        saveConfig();
        int level = 0;
        while (points >= 50 * (level + 1) * (level + 2)) level++;
        msg(p, "You won! Points: " + points + " | Level: " + level);
        ItemStack money = getConfig().getItemStack("money");
        if (money == null) return;
        money = money.clone();
        money.setAmount(Math.min(ThreadLocalRandom.current().nextInt(1, 17), money.getMaxStackSize()));
        p.getInventory().addItem(money).values().forEach(i -> p.getWorld().dropItem(p.getLocation(), i));
    }

    private void help(Player p) {
        boolean tr = "turkish".equals(getConfig().getString("lang." + p.getUniqueId()));
        msg(p, tr ? "--- BuildLord Yardım ---" : "--- BuildLord Help ---");
        msg(p, "/join <arena> - " + (tr ? "Oyuna katıl" : "Join a game"));
        msg(p, "/leave - " + (tr ? "Oyundan çık" : "Leave the game"));
        msg(p, "/language <English|Turkish> - " + (tr ? "Dili değiştir" : "Change language"));
        if (p.hasPermission("buildlord.admin")) msg(p, "/bl - " + (tr ? "Arena kurulumu" : "Arena setup"));
    }

    private boolean msg(Player p, String text) { p.sendMessage(text); return true; }

    private String write(Location l) {
        return l.getWorld().getName() + ";" + l.getX() + ";" + l.getY() + ";" + l.getZ() + ";" + l.getYaw() + ";" + l.getPitch();
    }

    private Location read(String s) {
        if (s == null) return null;
        String[] v = s.split(";");
        World w = Bukkit.getWorld(v[0]);
        return w == null ? null : new Location(w, Double.parseDouble(v[1]), Double.parseDouble(v[2]),
                Double.parseDouble(v[3]), Float.parseFloat(v[4]), Float.parseFloat(v[5]));
    }

    @EventHandler public void onHelp(PlayerCommandPreprocessEvent e) {
        if (e.getMessage().equalsIgnoreCase("/help")) { e.setCancelled(true); help(e.getPlayer()); }
    }
    @EventHandler public void onJoin(PlayerJoinEvent e) { restore(e.getPlayer()); }
    @EventHandler public void onQuit(PlayerQuitEvent e) { leave(e.getPlayer()); }
    @EventHandler public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && gameOf(p) != null && e.getCause() != EntityDamageEvent.DamageCause.KILL) e.setCancelled(true);
    }
    @EventHandler public void onDeath(PlayerDeathEvent e) {
        Player p = e.getEntity();
        if (gameOf(p) == null) return;
        e.setKeepInventory(true);
        e.getDrops().clear();
        getServer().getScheduler().runTask(this, () -> { p.spigot().respawn(); leave(p); });
    }
    @EventHandler public void onFood(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p && gameOf(p) != null) e.setCancelled(true);
    }
    @EventHandler public void onBreak(BlockBreakEvent e) { if (gameOf(e.getPlayer()) != null) e.setCancelled(true); }
    @EventHandler public void onPlace(BlockPlaceEvent e) { if (gameOf(e.getPlayer()) != null) e.setCancelled(true); }
    @EventHandler public void onDrop(PlayerDropItemEvent e) { if (gameOf(e.getPlayer()) != null) e.setCancelled(true); }
}
