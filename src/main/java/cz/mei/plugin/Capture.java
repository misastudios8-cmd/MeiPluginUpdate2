package cz.mei.plugin;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.data.Openable;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import java.util.*;

/** TheThroneTitan: pavuciny, kapitulace, odvedeni do cely a tajny vychod na mace. */
final class Capture implements Listener {
    private enum Step { WEB, ASK, FOLLOW, DEPOSIT, ENTRY, CELL_WALK, CELL_WAIT, CELL_SPEECH }

    private final Main plugin;
    private final Set<UUID> fighters = new HashSet<>();
    private final Set<UUID> prisoners = new HashSet<>();
    private final List<Player> captives = new ArrayList<>();
    private final Map<UUID, Boolean> answers = new HashMap<>();
    private final List<Block> webs = new ArrayList<>();
    private final Deque<Location> path = new ArrayDeque<>();
    private Bots.Bot king;
    private Step step;
    private int timer, index, ticks, nextCell;

    Capture(Main plugin) { this.plugin = plugin; }

    void fight(Bots.Bot titan, Player p) {
        king = titan;
        fighters.add(p.getUniqueId());
    }

    private Location at(World w, double x, double y, double z) {
        return new Location(w, Kingdom.X2 + x + 0.5, y, Kingdom.Z2 + z + 0.5);
    }

    private void say(String text) {
        for (Player p : captives) p.sendMessage(Component.text("<TheThroneTitan> " + text));
    }

    private void go(Step s) {
        step = s;
        timer = 0;
    }

    /** Volne cely v ulicce mezi radami -108 a -72. */
    private int[] cell(int n) {
        int[] xs = {-48, -12, -21, -30, -39, 33, 42, 51};
        int x = xs[(n / 2) % xs.length];
        boolean south = n % 2 == 0; // rada -72 ma dvere na severu
        return new int[]{x, south ? -72 : -108, south ? -72 : -102, south ? -1 : 1};
    }

    void tick() {
        ticks++;
        if (ticks % 10 == 0) effects();
        if (king == null || !king.entity.isValid()) {
            if (step != null) stop();
            return;
        }
        if (step == null) {
            if (ticks % 10 == 0) check();
            return;
        }
        captives.removeIf(p -> !p.isOnline() || p.isDead() || !p.getWorld().equals(king.entity.getWorld()));
        if (captives.isEmpty()) { stop(); return; }
        timer++;
        World w = king.entity.getWorld();
        switch (step) {
            case WEB -> {
                Player p = captives.get(Math.min(index, captives.size() - 1));
                if (king.go == null && king.entity.getLocation().distanceSquared(p.getLocation()) > 9) king.go = p.getLocation();
                if (king.entity.getLocation().distanceSquared(p.getLocation()) <= 10 || timer > 120) {
                    king.go = null;
                    hold(Material.COBWEB);
                    lookAt(p.getLocation());
                    if (timer % 10 == 0) {
                        Block feet = p.getLocation().getBlock();
                        Block b = webs.contains(feet) ? feet.getRelative(0, 1, 0) : feet;
                        if (b.isEmpty()) {
                            b.setType(Material.COBWEB, false);
                            webs.add(b);
                            king.entity.swingMainHand();
                        }
                        if (b.equals(feet)) return;
                        index++;
                        timer = 0;
                        if (index >= captives.size()) go(Step.ASK);
                    }
                }
            }
            case ASK -> {
                lookAt(captives.get(0).getLocation());
                if (timer == 100) say(captives.size() > 1 ? "Vzdavate se? (ano / ne)" : "Jestli se vzdavas? (ano / ne)");
                if (answers.containsValue(false) || timer > 900) {
                    say("Jak chces.");
                    clearWebs();
                    Player enemy = captives.get(0);
                    stop();
                    king.forced = enemy.getUniqueId();
                } else if (captives.stream().allMatch(p -> answers.getOrDefault(p.getUniqueId(), false))) {
                    clearWebs();
                    captives.forEach(p -> prisoners.add(p.getUniqueId()));
                    path.clear();
                    path.add(at(w, 18, Kingdom.Y + 1, -14));
                    path.add(at(w, 18, 10, -43));
                    go(Step.FOLLOW);
                }
            }
            case FOLLOW -> {
                if (timer == 100) say("Pojdte za mnou nebo vas zabiju.");
                if (timer > 120 && walkPath()) {
                    say("Dejte vsechny svoje veci do truhel.");
                    go(Step.DEPOSIT);
                }
            }
            case DEPOSIT -> {
                lookAt(captives.get(0).getLocation());
                if (timer % 20 == 0 && captives.stream().allMatch(p -> p.getInventory().isEmpty()
                        && p.getLocation().distanceSquared(king.entity.getLocation()) < 200)) {
                    door(w, false, true);
                    path.clear();
                    path.add(at(w, 19, 10, -60));
                    go(Step.ENTRY);
                } else if (timer > 1800) betray();
            }
            case ENTRY -> {
                boolean through = captives.stream().allMatch(p -> p.getLocation().getZ() < Kingdom.Z2 - 56);
                if (walkPath() && through) {
                    door(w, false, false);
                    index = 0;
                    toCell(w);
                } else if (timer > 900) betray();
            }
            case CELL_WALK -> {
                if (walkPath()) {
                    int[] c = cell(nextCell);
                    setDoor(w, c, true);
                    Player p = captives.get(index);
                    p.getWorld().dropItem(p.getLocation(), new ItemStack(Material.ROTTEN_FLESH, 32)).setPickupDelay(0);
                    go(Step.CELL_WAIT);
                }
            }
            case CELL_WAIT -> {
                int[] c = cell(nextCell);
                Location l = captives.get(index).getLocation();
                double x = l.getX() - Kingdom.X2, z = l.getZ() - Kingdom.Z2;
                lookAt(l);
                if (x > c[0] + 1 && x < c[0] + 6 && z > c[1] + 1 && z < c[1] + 6) {
                    setDoor(w, c, false);
                    go(Step.CELL_SPEECH);
                } else if (timer > 900) betray();
            }
            case CELL_SPEECH -> {
                lookAt(captives.get(index).getLocation());
                if (timer == 100) captives.get(index).sendMessage(Component.text("<TheThroneTitan> Tohle ted bude tvoje cela a zustan v ni nebo smrt."));
                if (timer == 200) {
                    nextCell++;
                    index++;
                    if (index < captives.size()) {
                        say("A ty pojd taky za mnou.");
                        toCell(w);
                    } else {
                        say("Uzivejte svoje cely.");
                        stop();
                    }
                }
            }
        }
    }

    private void check() {
        for (UUID id : fighters) {
            Player p = Bukkit.getPlayer(id);
            if (p == null || p.isDead() || p.getGameMode() != GameMode.SURVIVAL || p.getHealth() > 8) continue;
            var inv = p.getInventory();
            if (inv.getItemInMainHand().getType() == Material.TOTEM_OF_UNDYING
                    || inv.getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING) continue;
            if (!p.getWorld().equals(king.entity.getWorld()) || p.getLocation().distanceSquared(king.entity.getLocation()) > 3600) continue;
            captives.clear();
            for (Player other : p.getWorld().getPlayers()) {
                if (other.getGameMode() == GameMode.SURVIVAL && other.getLocation().distanceSquared(p.getLocation()) < 900) captives.add(other);
            }
            answers.clear();
            index = 0;
            plugin.kingdom.ceasefire();
            king.stun = 0;
            go(Step.WEB);
            return;
        }
    }

    private void toCell(World w) {
        int[] c = cell(nextCell);
        path.clear();
        path.add(at(w, 19, 10, -87));
        path.add(at(w, c[0] + 2, 10, -87));
        path.add(at(w, c[0] + 2, 10, c[2] + c[3] * 2));
        go(Step.CELL_WALK);
    }

    private boolean walkPath() {
        if (king.go != null) return false;
        if (path.isEmpty()) return true;
        king.go = path.poll();
        return false;
    }

    private void betray() {
        Player p = captives.get(0);
        stop();
        king.forced = p.getUniqueId();
    }

    private void stop() {
        clearWebs();
        fighters.clear();
        captives.clear();
        path.clear();
        step = null;
        if (king != null) {
            king.go = null;
            hold(Material.MACE);
        }
    }

    private void clearWebs() {
        webs.forEach(b -> { if (b.getType() == Material.COBWEB) b.setType(Material.AIR, false); });
        webs.clear();
    }

    private void hold(Material m) {
        if (king.entity.getEquipment().getItemInMainHand().getType() == m) return;
        king.entity.getEquipment().setItemInMainHand(m == Material.MACE ? king.kit.items[4] : new ItemStack(m));
    }

    private void lookAt(Location l) {
        var m = king.entity;
        Location look = m.getLocation().setDirection(l.toVector().subtract(m.getLocation().toVector()));
        m.setRotation(look.getYaw(), Math.max(-60, Math.min(60, look.getPitch())));
    }

    private void setDoor(World w, int[] c, boolean open) {
        Block b = at(w, c[0] + 2, 10, c[2]).getBlock();
        if (b.getBlockData() instanceof Openable o) {
            o.setOpen(open);
            b.setBlockData(o, false);
            w.playSound(b.getLocation(), open ? Sound.BLOCK_IRON_DOOR_OPEN : Sound.BLOCK_IRON_DOOR_CLOSE, 1f, 1f);
        }
    }

    /** 3x3 dvere z ancient debris: vstup (false) nebo tajny vychod (true). */
    private void door(World w, boolean secret, boolean open) {
        for (int a = 0; a < 3; a++) {
            for (int y = 10; y <= 12; y++) {
                Block b = (secret ? at(w, -91, y, -96 + a) : at(w, 18 + a, y, -56)).getBlock();
                b.setType(open ? Material.AIR : Material.ANCIENT_DEBRIS, false);
            }
        }
        w.playSound(secret ? at(w, -91, 11, -95) : at(w, 19, 11, -56), Sound.BLOCK_PISTON_CONTRACT, 2f, 0.6f);
    }

    private void effects() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!prisoners.contains(p.getUniqueId())) continue;
            double x = p.getLocation().getX() - Kingdom.X2, z = p.getLocation().getZ() - Kingdom.Z2;
            boolean inPrison = x > -91 && x < 91 && z > -171 && z < -56 && p.getLocation().getY() < 31;
            if (inPrison) {
                p.addPotionEffect(new PotionEffect(PotionEffectType.MINING_FATIGUE, PotionEffect.INFINITE_DURATION, 2));
            } else {
                p.removePotionEffect(PotionEffectType.MINING_FATIGUE);
                if (x <= -91) p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 80, 0, false, false));
                if (x <= -126 || p.getLocation().getY() < 0) prisoners.remove(p.getUniqueId());
            }
        }
    }

    @EventHandler
    public void chat(AsyncChatEvent e) {
        String text = PlainTextComponentSerializer.plainText().serialize(e.message()).trim().toLowerCase();
        if (!text.equals("ano") && !text.equals("ne")) return;
        UUID id = e.getPlayer().getUniqueId();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (step == Step.ASK) answers.put(id, text.equals("ano"));
        });
    }

    @EventHandler
    public void hopper(InventoryPickupItemEvent e) {
        Location l = e.getInventory().getLocation();
        if (l == null || l.getBlockX() != Kingdom.X2 - 89 || l.getBlockY() != 10 || l.getBlockZ() != Kingdom.Z2 - 92) return;
        e.setCancelled(true);
        var item = e.getItem();
        item.setPickupDelay(20);
        item.teleport(l.clone().add(1.5, 1.2, 0.5));
        item.setVelocity(new org.bukkit.util.Vector(0.15, 0.2, 0));
        if (item.getItemStack().getType() != Material.MACE) return;
        World w = l.getWorld();
        door(w, true, true);
        Bukkit.getScheduler().runTaskLater(plugin, () -> door(w, true, false), 100L);
    }
}
