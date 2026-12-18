package pl.antybot;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class AntiBotPlugin extends JavaPlugin implements Listener {

    private enum Challenge { SNEAK, LOOK, GUI }

    private record Color(Material material, String name) {}

    private static final List<Color> COLORS = List.of(
            new Color(Material.RED_WOOL, "czerwona"),
            new Color(Material.BLUE_WOOL, "niebieska"),
            new Color(Material.LIME_WOOL, "zielona"),
            new Color(Material.YELLOW_WOOL, "zolta"),
            new Color(Material.ORANGE_WOOL, "pomaranczowa"),
            new Color(Material.PURPLE_WOOL, "fioletowa"),
            new Color(Material.WHITE_WOOL, "biala"),
            new Color(Material.BLACK_WOOL, "czarna")
    );

    private static final class Session {
        final Deque<Challenge> queue = new ArrayDeque<>();
        Challenge current;
        int progress;      // kucniecia / etap patrzenia
        int target;        // ile kucniec
        int failures;
        Material guiTarget;
        Inventory gui;
        BukkitTask timeout;
    }

    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Set<UUID> verified = new HashSet<>();
    private final Random random = new Random();
    private File verifiedFile;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        verifiedFile = new File(getDataFolder(), "verified.yml");
        if (verifiedFile.exists()) {
            YamlConfiguration yml = YamlConfiguration.loadConfiguration(verifiedFile);
            for (String s : yml.getStringList("verified")) {
                try { verified.add(UUID.fromString(s)); } catch (IllegalArgumentException ignored) {}
            }
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        // gracze online przy /reload
        for (Player p : Bukkit.getOnlinePlayers()) startSession(p);
    }

    @Override
    public void onDisable() {
        for (UUID id : new ArrayList<>(sessions.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.setInvulnerable(false);
            Session s = sessions.remove(id);
            if (s != null && s.timeout != null) s.timeout.cancel();
        }
    }

    // ---------- start / koniec ----------

    private void startSession(Player p) {
        if (p.hasPermission("antybot.bypass") || verified.contains(p.getUniqueId())) return;

        Session s = new Session();
        List<Challenge> all = new ArrayList<>(List.of(Challenge.values()));
        Collections.shuffle(all, random);
        int count = Math.min(getConfig().getInt("challenges-required", 2), all.size());
        for (int i = 0; i < count; i++) s.queue.add(all.get(i));

        sessions.put(p.getUniqueId(), s);
        p.setInvulnerable(true);

        int timeout = getConfig().getInt("timeout-seconds", 30);
        s.timeout = Bukkit.getScheduler().runTaskLater(this, () -> {
            if (sessions.containsKey(p.getUniqueId())) fail(p, "Nie przeszedles weryfikacji w czasie.");
        }, timeout * 20L);

        p.sendMessage(Component.text("[AntiBot] ", NamedTextColor.GOLD)
                .append(Component.text("Szybka weryfikacja, masz " + timeout + " s.", NamedTextColor.YELLOW)));
        nextChallenge(p, s);
    }

    private void nextChallenge(Player p, Session s) {
        s.current = s.queue.poll();
        s.progress = 0;
        if (s.current == null) { pass(p); return; }

        switch (s.current) {
            case SNEAK -> {
                s.target = 3 + random.nextInt(3);
                say(p, "Kucnij (SHIFT) " + s.target + " razy.");
            }
            case LOOK -> say(p, "Spojrz prosto w gore, a potem prosto w dol.");
            case GUI -> openGui(p, s);
        }
    }

    private void openGui(Player p, Session s) {
        Color target = COLORS.get(random.nextInt(COLORS.size()));
        s.guiTarget = target.material();

        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < 27; i++) slots.add(i);
        Collections.shuffle(slots, random);

        Inventory inv = Bukkit.createInventory(null, 27, Component.text("Weryfikacja"));
        for (int i = 0; i < COLORS.size(); i++) {
            inv.setItem(slots.get(i), new ItemStack(COLORS.get(i).material()));
        }
        s.gui = inv;
        say(p, "Kliknij " + target.name() + " welne.");
        p.openInventory(inv);
    }

    private void pass(Player p) {
        Session s = sessions.remove(p.getUniqueId());
        if (s != null && s.timeout != null) s.timeout.cancel();
        p.setInvulnerable(false);
        if (getConfig().getBoolean("remember-verified", true)) {
            verified.add(p.getUniqueId());
            saveVerified();
        }
        p.sendMessage(Component.text("[AntiBot] ", NamedTextColor.GOLD)
                .append(Component.text("Jestes czlowiekiem. Milej gry!", NamedTextColor.GREEN)));
    }

    private void fail(Player p, String reason) {
        Session s = sessions.remove(p.getUniqueId());
        if (s != null && s.timeout != null) s.timeout.cancel();
        p.setInvulnerable(false);
        p.kick(Component.text("AntiBot: " + reason, NamedTextColor.RED));
    }

    private void say(Player p, String msg) {
        p.sendMessage(Component.text("> ", NamedTextColor.GRAY)
                .append(Component.text(msg, NamedTextColor.AQUA)));
        p.sendActionBar(Component.text(msg, NamedTextColor.AQUA));
    }

    private void saveVerified() {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("verified", verified.stream().map(UUID::toString).toList());
        try { yml.save(verifiedFile); } catch (IOException e) { getLogger().warning("Nie zapisano verified.yml: " + e.getMessage()); }
    }

    // ---------- eventy: logika zadan ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        startSession(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Session s = sessions.remove(e.getPlayer().getUniqueId());
        if (s != null && s.timeout != null) s.timeout.cancel();
        e.getPlayer().setInvulnerable(false);
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent e) {
        Player p = e.getPlayer();
        Session s = sessions.get(p.getUniqueId());
        if (s == null || s.current != Challenge.SNEAK || !e.isSneaking()) return;
        s.progress++;
        p.sendActionBar(Component.text("Kucniecia: " + s.progress + "/" + s.target, NamedTextColor.AQUA));
        if (s.progress >= s.target) nextChallenge(p, s);
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        Session s = sessions.get(p.getUniqueId());
        if (s == null) return;

        // zamroz pozycje, kamera wolna
        if (e.hasChangedPosition()) {
            Location from = e.getFrom();
            Location to = e.getTo();
            e.setTo(new Location(from.getWorld(), from.getX(), from.getY(), from.getZ(),
                    to.getYaw(), to.getPitch()));
        }

        if (s.current == Challenge.LOOK) {
            float pitch = e.getTo().getPitch();
            if (s.progress == 0 && pitch <= -80) {
                s.progress = 1;
                p.sendActionBar(Component.text("Teraz w dol!", NamedTextColor.AQUA));
            } else if (s.progress == 1 && pitch >= 80) {
                nextChallenge(p, s);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onGuiClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Session s = sessions.get(p.getUniqueId());
        if (s == null) return;
        e.setCancelled(true);
        if (s.current != Challenge.GUI || e.getClickedInventory() != s.gui) return;

        ItemStack clicked = e.getCurrentItem();
        if (clicked == null || clicked.getType() == Material.AIR) return;

        if (clicked.getType() == s.guiTarget) {
            Bukkit.getScheduler().runTask(this, () -> {
                p.closeInventory();
                s.gui = null;
                nextChallenge(p, s);
            });
        } else {
            s.failures++;
            if (s.failures >= getConfig().getInt("max-failures", 3)) {
                Bukkit.getScheduler().runTask(this, () -> fail(p, "Za duzo blednych odpowiedzi."));
            } else {
                p.sendMessage(Component.text("Zle! Sprobuj jeszcze raz.", NamedTextColor.RED));
            }
        }
    }

    @EventHandler
    public void onGuiClose(InventoryCloseEvent e) {
        if (!(e.getPlayer() instanceof Player p)) return;
        Session s = sessions.get(p.getUniqueId());
        if (s == null || s.current != Challenge.GUI || s.gui == null) return;
        if (e.getInventory() != s.gui) return;
        // nie pozwol zamknac GUI
        Bukkit.getScheduler().runTask(this, () -> {
            Session now = sessions.get(p.getUniqueId());
            if (now != null && now.current == Challenge.GUI && now.gui != null && p.isOnline()) {
                p.openInventory(now.gui);
            }
        });
    }

    // ---------- blokady dla niezweryfikowanych ----------

    private boolean locked(Player p) { return sessions.containsKey(p.getUniqueId()); }

    @EventHandler public void onChat(AsyncChatEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onCmd(PlayerCommandPreprocessEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onInteract(PlayerInteractEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onDrop(PlayerDropItemEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onBreak(BlockBreakEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onPlace(BlockPlaceEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void onSwap(PlayerSwapHandItemsEvent e) { if (locked(e.getPlayer())) e.setCancelled(true); }

    @EventHandler
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && locked(p)) e.setCancelled(true);
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && locked(p)) e.setCancelled(true);
    }
}
