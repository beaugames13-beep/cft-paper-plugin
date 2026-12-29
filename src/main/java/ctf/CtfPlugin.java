package ctf;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Team;

import net.kyori.adventure.text.format.NamedTextColor;

import java.util.*;

public class CtfPlugin extends JavaPlugin implements Listener {
    static final class Flag {
        final String id;
        final ChatColor chat;
        final NamedTextColor named;
        final Color colour;
        Location block;
        String carrier;
        int score, hits, lastHit;
        BlockDisplay shell;
        ItemDisplay banner;
        ArmorStand dot;
        Flag(String id, ChatColor chat, NamedTextColor named, Color colour) {
            this.id = id; this.chat = chat; this.named = named; this.colour = colour;
        }
        String name() { return id.toUpperCase(Locale.ROOT); }
    }

    private final Flag red = new Flag("red", ChatColor.RED, NamedTextColor.RED, Color.fromRGB(0xFF5555));
    private final Flag blue = new Flag("blue", ChatColor.BLUE, NamedTextColor.BLUE, Color.fromRGB(0x5555FF));
    private final Map<String, Flag> teams = new HashMap<>();
    private final Map<String, Integer> captures = new HashMap<>();
    private final Set<String> choosers = new HashSet<>();
    private NamespacedKey armourKey, teamKey, chooserKey;
    private BossBar timerBar, scoreBar, topBar;
    private boolean running, picked;
    private int duration, left, clock;

    @Override
    public void onEnable() {
        armourKey = new NamespacedKey(this, "old_armour");
        teamKey = new NamespacedKey(this, "team_item");
        chooserKey = new NamespacedKey(this, "chooser");
        timerBar = Bukkit.createBossBar("Time", BarColor.GREEN, BarStyle.SOLID);
        scoreBar = Bukkit.createBossBar("Score", BarColor.WHITE, BarStyle.SOLID);
        topBar = Bukkit.createBossBar("Top", BarColor.YELLOW, BarStyle.SOLID);
        duration = getConfig().getInt("duration", 600 * 20);
        choosers.addAll(getConfig().getStringList("choosers"));
        for (Flag f : List.of(red, blue)) {
            String v = getConfig().getString("flags." + f.id);
            if (v == null) continue;
            String[] a = v.split(";");
            World w = Bukkit.getWorld(a[0]);
            if (w == null) continue;
            f.block = new Location(w, Integer.parseInt(a[1]), Integer.parseInt(a[2]), Integer.parseInt(a[3]));
            spawn(f);
        }
        if (!getConfig().contains("auto-update", true)) {
            getConfig().set("auto-update", false);
            saveConfig();
        }
        if (getConfig().getBoolean("auto-update")) {
            Bukkit.getScheduler().runTaskAsynchronously(this, this::checkForUpdate);
        }
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new CreativeMenu(this), this);
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
    }

    // Downloads a newer GitHub release into the update folder. It installs on the next restart.
    private void checkForUpdate() {
        try {
            var client = java.net.http.HttpClient.newBuilder()
                    .followRedirects(java.net.http.HttpClient.Redirect.NORMAL)
                    .connectTimeout(java.time.Duration.ofSeconds(10)).build();
            var api = java.net.URI.create("https://api.github.com/repos/beaugames13-beep/cft-paper-plugin/releases/latest");
            var reply = client.send(java.net.http.HttpRequest.newBuilder(api).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            if (reply.statusCode() != 200) return;
            var tag = java.util.regex.Pattern.compile("\"tag_name\"\\s*:\\s*\"build-(\\d+)\"").matcher(reply.body());
            var link = java.util.regex.Pattern.compile("\"browser_download_url\"\\s*:\\s*\"([^\"]+\\.jar)\"").matcher(reply.body());
            if (!tag.find() || !link.find()) return;
            int latest = Integer.parseInt(tag.group(1));
            String own = getDescription().getVersion();
            if (own.matches("\\d+") && Integer.parseInt(own) >= latest) return;

            var folder = getServer().getUpdateFolderFile().toPath();
            java.nio.file.Files.createDirectories(folder);
            var part = folder.resolve(getFile().getName() + ".part");
            var download = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(link.group(1))).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofFile(part));
            if (download.statusCode() != 200) {
                java.nio.file.Files.deleteIfExists(part);
                return;
            }
            java.nio.file.Files.move(part, folder.resolve(getFile().getName()),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            getLogger().info("Downloaded build " + latest + ". It will install on the next restart.");
        } catch (Exception e) {
            getLogger().warning("Update check failed: " + e.getMessage());
        }
    }

    @Override
    public void onDisable() {
        endEvent();
        remove(red);
        remove(blue);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName();
        String first = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        Player p = sender instanceof Player player ? player : null;
        Flag f = first.equals("red") ? red : first.equals("blue") ? blue : null;
        switch (name) {
            case "set" -> {
                if (p == null || f == null || args.length < 2 || !args[1].equalsIgnoreCase("flag")) return false;
                if (running) return say(sender, "End the event before moving flags");
                Location at = p.getLocation().getBlock().getLocation().subtract(0, 1, 0);
                if (args.length >= 5) {
                    try {
                        at = new Location(p.getWorld(), Integer.parseInt(args[2]), Integer.parseInt(args[3]), Integer.parseInt(args[4]));
                    } catch (NumberFormatException e) {
                        return say(sender, "Coordinates must be whole numbers");
                    }
                }
                clearButton(f);
                remove(f);
                f.block = at;
                spawn(f);
                save();
                return say(sender, f.name() + " flag set at " + at.getBlockX() + " " + at.getBlockY() + " " + at.getBlockZ());
            }
            case "remove" -> {
                if (!first.equals("flags")) return false;
                if (running) return say(sender, "Run /end event first");
                deleteFlag(red);
                deleteFlag(blue);
                return say(sender, "Both flags removed");
            }
            case "flags" -> {
                if (p == null) return say(sender, "Run this in game");
                p.getInventory().addItem(flagItem(red), flagItem(blue));
                return true;
            }
            case "menuaccess" -> {
                List<String> players = new ArrayList<>(getConfig().getStringList("menu-players"));
                if (first.equals("list")) {
                    return say(sender, "Menu access: " + (players.isEmpty() ? "nobody" : String.join(", ", players)));
                }
                if (args.length != 2 || !(first.equals("add") || first.equals("remove"))) return false;
                String target = args[1].toLowerCase(Locale.ROOT);
                players.remove(target);
                if (first.equals("add")) {
                    players.add(target);
                } else {
                    Player online = Bukkit.getPlayerExact(args[1]);
                    if (online != null) online.closeInventory();
                }
                getConfig().set("menu-players", players);
                saveConfig();
                return say(sender, args[1] + (first.equals("add") ? " can now use the menu" : " can no longer use the menu"));
            }
            case "join" -> {
                if (p == null || f == null) return false;
                if (red.carrier != null || blue.carrier != null) return say(sender, "Wait until no flag is being carried");
                join(p.getName(), f);
                sync();
                return say(sender, "You joined " + f.name());
            }
            case "chooser" -> {
                if (p == null) return say(sender, "Run this in game");
                int amount = 16;
                try {
                    if (args.length > 0) amount = Math.max(1, Math.min(64, Integer.parseInt(first)));
                } catch (NumberFormatException e) {
                    return false;
                }
                ItemStack item = chooserItem();
                item.setAmount(amount);
                p.getInventory().addItem(item);
                return true;
            }
            case "split" -> {
                return first.equals("teams") && split(sender);
            }
            case "start" -> {
                return first.equals("event") && startEvent(sender);
            }
            case "end" -> {
                if (!first.equals("event")) return false;
                if (!running && teams.isEmpty()) return say(sender, "No event or teams to end");
                endEvent();
                return true;
            }
            case "capture" -> {
                if (args.length != 5 || !String.join(" ", args[0], args[1], args[2]).equalsIgnoreCase("flag timer set")) return false;
                int unit = switch (args[4].toLowerCase(Locale.ROOT)) {
                    case "seconds" -> 1;
                    case "minutes" -> 60;
                    case "hours" -> 3600;
                    default -> 0;
                };
                long amount;
                try {
                    amount = Long.parseLong(args[3]);
                } catch (NumberFormatException e) {
                    return false;
                }
                if (unit == 0 || amount < 1 || amount > 100000) return false;
                duration = (int) Math.min(amount * unit, 86400) * 20;
                if (running) left = duration;
                save();
                return say(sender, "Timer set to " + time(duration));
            }
            default -> {
                return false;
            }
        }
    }

    private boolean say(CommandSender to, String text) {
        to.sendMessage(text);
        return true;
    }

    private Flag other(Flag f) { return f == red ? blue : red; }

    private void vanilla(World w, String command) {
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                "minecraft:execute in " + w.getKey() + " run " + command);
    }

    private void spawn(Flag f) {
        World w = f.block.getWorld();
        f.block.getChunk().addPluginChunkTicket(this);
        f.shell = w.spawn(f.block, BlockDisplay.class, d -> {
            d.setBlock(Bukkit.createBlockData(f == red ? Material.RED_STAINED_GLASS : Material.BLUE_STAINED_GLASS));
            org.bukkit.util.Transformation t = d.getTransformation();
            t.getTranslation().set(-0.005f, -0.005f, -0.005f);
            t.getScale().set(1.01f, 1.01f, 1.01f);
            d.setTransformation(t);
            d.setGlowing(true);
            d.setGlowColorOverride(f.colour);
            d.setPersistent(false);
        });
        f.banner = w.spawn(f.block.clone().add(0.5, 2, 0.5), ItemDisplay.class, d -> {
            d.setItemStack(new ItemStack(f == red ? Material.RED_BANNER : Material.BLUE_BANNER));
            d.setTeleportDuration(2);
            d.setPersistent(false);
        });
        f.dot = w.spawn(f.block.clone().add(0.5, 1, 0.5), ArmorStand.class, a -> {
            a.setVisible(false);
            a.setMarker(true);
            a.setGravity(false);
            a.setPersistent(false);
        });
        vanilla(w, "minecraft:attribute " + f.dot.getUniqueId() + " minecraft:waypoint_transmit_range base set 60000000");
        vanilla(w, "minecraft:waypoint modify " + f.dot.getUniqueId() + " color " + f.id);
    }

    private void remove(Flag f) {
        for (Entity e : new Entity[]{f.shell, f.banner, f.dot}) {
            if (e != null) e.remove();
        }
        if (f.block != null) {
            Flag o = other(f);
            boolean shared = o.block != null && o.block.getChunk().equals(f.block.getChunk());
            if (!shared) f.block.getChunk().removePluginChunkTicket(this);
        }
        f.carrier = null;
    }

    private void sendHome(Flag f) {
        if (f.carrier != null) {
            Player p = Bukkit.getPlayerExact(f.carrier);
            if (p != null) {
                p.removePotionEffect(PotionEffectType.GLOWING);
                p.removePotionEffect(PotionEffectType.SLOWNESS);
            }
        }
        f.carrier = null;
        if (f.banner != null) f.banner.teleport(f.block.clone().add(0.5, 2, 0.5));
        if (f.dot != null) f.dot.teleport(f.block.clone().add(0.5, 1, 0.5));
    }

    private void makeTeam(Flag f) {
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        Team team = board.getTeam("ctf_" + f.id);
        if (team == null) team = board.registerNewTeam("ctf_" + f.id);
        team.color(f.named);
        team.setAllowFriendlyFire(false);
    }

    private void join(String name, Flag f) {
        makeTeam(f);
        teams.put(name, f);
        Bukkit.getScoreboardManager().getMainScoreboard().getTeam("ctf_" + f.id).addEntry(name);
    }

    private void autoJoin() {
        if (picked) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (teams.containsKey(p.getName())) continue;
            long reds = teams.values().stream().filter(t -> t == red).count();
            join(p.getName(), reds <= teams.size() - reds ? red : blue);
        }
    }

    private boolean split(CommandSender sender) {
        if (running) return say(sender, "End the event before splitting teams");
        List<String> names = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Block under = p.getLocation().getBlock();
            if (!p.isDead() && p.getGameMode() != GameMode.SPECTATOR
                    && (isChooser(under.getRelative(0, -1, 0)) || isChooser(under.getRelative(0, -2, 0)))) {
                names.add(p.getName());
            }
        }
        if (names.size() < 2) return say(sender, "At least 2 players need to stand on Team Chooser blocks");
        clearTeams();
        Collections.shuffle(names);
        Flag next = Math.random() < 0.5 ? red : blue;
        for (String n : names) {
            join(n, next);
            next = other(next);
        }
        picked = true;
        sync();
        for (Player p : Bukkit.getOnlinePlayers()) p.sendTitle("Teams picked!", "", 10, 60, 10);
        return true;
    }

    private void clearTeams() {
        for (var e : teams.entrySet()) {
            Team team = Bukkit.getScoreboardManager().getMainScoreboard().getTeam("ctf_" + e.getValue().id);
            if (team != null) team.removeEntry(e.getKey());
        }
        teams.clear();
        picked = false;
    }

    private boolean startEvent(CommandSender sender) {
        if (running) return say(sender, "The event is already running");
        if (red.block == null || blue.block == null) return say(sender, "Set both flags first");
        for (Flag f : List.of(red, blue)) {
            remove(f);
            spawn(f);
            f.score = 0;
        }
        captures.clear();
        autoJoin();
        running = true;
        left = duration;
        sync();
        hud();
        for (Player p : Bukkit.getOnlinePlayers()) p.sendTitle("Capture the Flag!", "", 10, 60, 10);
        return true;
    }

    private void endEvent() {
        if (running) {
            running = false;
            sendHome(red);
            sendHome(blue);
            String result = red.score == blue.score ? "It's a draw " : red.score > blue.score ? "RED wins " : "BLUE wins ";
            for (Player p : Bukkit.getOnlinePlayers()) p.sendTitle(result + red.score + "-" + blue.score, "", 10, 80, 10);
        }
        timerBar.removeAll();
        scoreBar.removeAll();
        topBar.removeAll();
        clearTeams();
        sync();
    }

    private void tick() {
        if (++clock % 20 == 0) {
            if (running) autoJoin();
            sync();
        }
        if (!running) return;
        if (--left <= 0) {
            endEvent();
            return;
        }
        timerBar.setProgress(Math.min(1.0, (double) left / duration));
        if (left % 20 == 0) hud();

        for (Flag f : List.of(red, blue)) {
            if (f.carrier == null) continue;
            Player p = Bukkit.getPlayerExact(f.carrier);
            if (p == null || p.isDead() || p.getGameMode() == GameMode.SPECTATOR || !p.getWorld().equals(f.block.getWorld())) {
                Bukkit.broadcastMessage("The " + f.name() + " flag has returned to base");
                sendHome(f);
                continue;
            }
            Location over = p.getLocation();
            over.setYaw(0);
            over.setPitch(0);
            f.banner.teleport(over.clone().add(0, 3, 0));
            f.dot.teleport(over.clone().add(0, 1, 0));
            if (left % 10 == 0) curse(p);
            if (at(p, other(f))) {
                other(f).score++;
                captures.merge(f.carrier, 1, Integer::sum);
                Bukkit.broadcastMessage(f.carrier + " captured the " + f.name() + " flag!");
                sendHome(f);
                hud();
            }
        }

        for (Player p : Bukkit.getOnlinePlayers()) {
            Flag mine = teams.get(p.getName());
            if (mine == null || p.isDead() || p.getGameMode() == GameMode.SPECTATOR) continue;
            Flag enemy = other(mine);
            if (enemy.carrier == null && at(p, enemy)) {
                enemy.carrier = p.getName();
                enemy.hits = 0;
                curse(p);
                Bukkit.broadcastMessage(p.getName() + " took the " + enemy.name() + " flag!");
            }
        }
    }

    private void curse(Player p) {
        p.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 40, 0, true, false));
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 40, 0, true, false));
    }

    private boolean at(Player p, Flag f) {
        if (!p.getWorld().equals(f.block.getWorld())) return false;
        Location l = p.getLocation();
        double dx = l.getX() - (f.block.getX() + 0.5), dz = l.getZ() - (f.block.getZ() + 0.5);
        return dx * dx + dz * dz <= 2.25 && Math.abs(l.getY() - (f.block.getY() + 1)) <= 2.5;
    }

    private static String time(int ticks) {
        int s = (ticks + 19) / 20;
        return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }

    private void hud() {
        Flag first = blue.score > red.score ? blue : red;
        Flag second = other(first);
        timerBar.setTitle("Time left: " + time(left));
        timerBar.setColor(left > duration / 2 ? BarColor.GREEN : left > duration / 5 ? BarColor.YELLOW : BarColor.RED);
        timerBar.setProgress(Math.min(1.0, (double) left / duration));
        scoreBar.setTitle(first.chat + "1st " + first.name() + ": " + first.score
                + "   " + second.chat + "2nd " + second.name() + ": " + second.score);

        List<Map.Entry<String, Integer>> best = new ArrayList<>(captures.entrySet());
        best.sort((a, b) -> b.getValue() - a.getValue());
        StringBuilder line = new StringBuilder("Top players:");
        String[] places = {"1st", "2nd", "3rd"};
        for (int i = 0; i < 3; i++) {
            line.append("  ").append(places[i]).append(' ')
                    .append(i < best.size() ? best.get(i).getKey() + " (" + best.get(i).getValue() + ")" : "-");
        }
        topBar.setTitle(line.toString());
        for (Player p : Bukkit.getOnlinePlayers()) {
            timerBar.addPlayer(p);
            scoreBar.addPlayer(p);
            topBar.addPlayer(p);
        }
    }

    // Armour: the old set is stored on the player, so it survives relogs and restarts.
    private boolean isTeamItem(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(teamKey, PersistentDataType.BYTE);
    }

    private ItemStack teamItem(Material type, Color colour) {
        ItemStack item = new ItemStack(type);
        LeatherArmorMeta meta = (LeatherArmorMeta) item.getItemMeta();
        meta.setColor(colour);
        meta.getPersistentDataContainer().set(teamKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private void sync() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            AttributeInstance range = p.getAttribute(Attribute.WAYPOINT_TRANSMIT_RANGE);
            if (range != null) range.setBaseValue(running ? 0 : 60000000);
            if (p.isDead()) continue;
            Flag f = teams.get(p.getName());
            if (f != null) dress(p, f);
            else if (p.getPersistentDataContainer().has(armourKey, PersistentDataType.BYTE_ARRAY)) restore(p);
        }
    }

    private void dress(Player p, Flag f) {
        var data = p.getPersistentDataContainer();
        // boots, leggings, chestplate, helmet
        ItemStack[] worn = p.getInventory().getArmorContents();
        if (!data.has(armourKey, PersistentDataType.BYTE_ARRAY)) {
            ItemStack[] old = new ItemStack[4];
            for (int i = 0; i < 4; i++) old[i] = worn[i] == null || isTeamItem(worn[i]) ? ItemStack.empty() : worn[i];
            data.set(armourKey, PersistentDataType.BYTE_ARRAY, ItemStack.serializeItemsAsBytes(old));
            worn = new ItemStack[4];
        }
        Material[] types = {Material.LEATHER_BOOTS, Material.LEATHER_LEGGINGS, Material.LEATHER_CHESTPLATE, Material.LEATHER_HELMET};
        ItemStack[] next = new ItemStack[4];
        for (int i = 0; i < 4; i++) {
            if (worn[i] != null && !worn[i].isEmpty() && !isTeamItem(worn[i])) giveBack(p, worn[i]);
            next[i] = teamItem(types[i], f.colour);
        }
        p.getInventory().setArmorContents(next);
    }

    private void restore(Player p) {
        var data = p.getPersistentDataContainer();
        ItemStack[] old = ItemStack.deserializeItemsFromBytes(data.get(armourKey, PersistentDataType.BYTE_ARRAY));
        ItemStack[] contents = p.getInventory().getContents();
        for (int i = 0; i < contents.length; i++) {
            if (isTeamItem(contents[i])) p.getInventory().setItem(i, null);
        }
        ItemStack[] extra = p.getInventory().getArmorContents();
        p.getInventory().setArmorContents(old);
        data.remove(armourKey);
        for (ItemStack item : extra) {
            if (item != null && !item.isEmpty()) giveBack(p, item);
        }
    }

    private void giveBack(Player p, ItemStack item) {
        p.getInventory().addItem(item).values().forEach(rest -> p.getWorld().dropItem(p.getLocation(), rest));
    }

    private Material buttonType(Flag f) {
        return f == red ? Material.CRIMSON_BUTTON : Material.WARPED_BUTTON;
    }

    private ItemStack flagItem(Flag f) {
        ItemStack item = new ItemStack(buttonType(f));
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(f.chat + (f == red ? "Red" : "Blue") + " Flag");
        meta.getPersistentDataContainer().set(new NamespacedKey(this, "flag_item"), PersistentDataType.STRING, f.id);
        item.setItemMeta(meta);
        return item;
    }

    // The button sits on top of the flag block.
    private Block button(Flag f) {
        if (f.block == null) return null;
        Block b = f.block.getBlock().getRelative(0, 1, 0);
        return b.getType() == buttonType(f) ? b : null;
    }

    private void clearButton(Flag f) {
        Block b = button(f);
        if (b != null) b.setType(Material.AIR);
    }

    private void deleteFlag(Flag f) {
        clearButton(f);
        remove(f);
        f.block = null;
        f.shell = null;
        f.banner = null;
        f.dot = null;
        getConfig().set("flags." + f.id, null);
        saveConfig();
    }

    @EventHandler
    public void onBlockExplode(org.bukkit.event.block.BlockExplodeEvent e) {
        e.blockList().removeIf(this::isFlagBlock);
    }

    @EventHandler
    public void onEntityExplode(org.bukkit.event.entity.EntityExplodeEvent e) {
        e.blockList().removeIf(this::isFlagBlock);
    }

    @EventHandler
    public void onFlow(org.bukkit.event.block.BlockFromToEvent e) {
        if (isFlagBlock(e.getToBlock())) e.setCancelled(true);
    }

    private boolean isFlagBlock(Block b) {
        for (Flag f : List.of(red, blue)) {
            Block top = button(f);
            if (top != null && (b.equals(top) || b.equals(f.block.getBlock()))) return true;
        }
        return false;
    }

    private ItemStack chooserItem() {
        ItemStack item = new ItemStack(Material.SEA_LANTERN);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ChatColor.GOLD + "Team Chooser");
        meta.getPersistentDataContainer().set(chooserKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private static String key(Block b) {
        return b.getWorld().getName() + ";" + b.getX() + ";" + b.getY() + ";" + b.getZ();
    }

    private boolean isChooser(Block b) {
        return b.getType() == Material.SEA_LANTERN && choosers.contains(key(b));
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        ItemStack item = e.getItemInHand();
        String id = item.hasItemMeta() ? item.getItemMeta().getPersistentDataContainer()
                .get(new NamespacedKey(this, "flag_item"), PersistentDataType.STRING) : null;
        if (id != null) {
            Flag f = id.equals("red") ? red : blue;
            Block ground = e.getBlock().getRelative(0, -1, 0);
            if (!e.getPlayer().isOp() || running || !e.getBlockAgainst().equals(ground)) {
                e.setCancelled(true);
                e.getPlayer().sendMessage("Ops can place flags on top of a block while no game is running");
                return;
            }
            clearButton(f);
            remove(f);
            f.block = ground.getLocation();
            spawn(f);
            save();
            e.getPlayer().sendMessage(f.name() + " flag placed");
            return;
        }
        if (item.hasItemMeta() && item.getItemMeta().getPersistentDataContainer().has(chooserKey, PersistentDataType.BYTE)) {
            choosers.add(key(e.getBlock()));
            save();
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (isFlagBlock(e.getBlock())) {
            Flag f = e.getBlock().equals(button(red)) || (red.block != null && e.getBlock().equals(red.block.getBlock())) ? red : blue;
            if (!e.getPlayer().isOp() || running || !e.getBlock().equals(button(f))) {
                e.setCancelled(true);
                e.getPlayer().sendMessage("Only ops can remove a flag: break its button while no game is running");
                return;
            }
            e.setDropItems(false);
            if (e.getPlayer().getGameMode() != GameMode.CREATIVE) {
                e.getBlock().getWorld().dropItemNaturally(e.getBlock().getLocation(), flagItem(f));
            }
            deleteFlag(f);
            return;
        }
        if (!isChooser(e.getBlock())) return;
        choosers.remove(key(e.getBlock()));
        save();
        e.setDropItems(false);
        if (e.getPlayer().getGameMode() != GameMode.CREATIVE) {
            e.getBlock().getWorld().dropItemNaturally(e.getBlock().getLocation(), chooserItem());
        }
    }

    // Five enemy hits knock the flag off its carrier.
    @EventHandler(ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (!running || !(e.getEntity() instanceof Player victim) || e.getFinalDamage() <= 0) return;
        Object source = e.getDamager();
        if (source instanceof Projectile shot) source = shot.getShooter();
        if (!(source instanceof Player attacker)) return;
        Flag mine = teams.get(victim.getName());
        Flag theirs = teams.get(attacker.getName());
        if (mine == null || theirs == null || mine == theirs) return;
        Flag held = other(mine);
        if (!victim.getName().equals(held.carrier)) return;
        e.setDamage(0.01); // keeps knockback without killing before the fifth hit
        if (clock - held.lastHit < 10) return;
        held.lastHit = clock;
        if (++held.hits < 5) {
            attacker.sendActionBar(net.kyori.adventure.text.Component.text("Hit " + held.hits + "/5"));
            return;
        }
        Bukkit.broadcastMessage("The " + held.name() + " flag has been knocked back to base!");
        sendHome(held);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        Flag mine = teams.get(e.getPlayer().getName());
        if (!running || mine == null || mine.block == null) return;
        e.setRespawnLocation(mine.block.clone().add(0.5, 1, 0.5));
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        e.getDrops().removeIf(this::isTeamItem);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (isTeamItem(e.getCurrentItem())) e.setCancelled(true);
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        if (isTeamItem(e.getItemDrop().getItemStack())) e.setCancelled(true);
    }

    @EventHandler
    public void onTyped(PlayerCommandPreprocessEvent e) {
        if (e.getMessage().trim().equalsIgnoreCase("/team split")) e.setMessage("/split teams");
    }

    private void save() {
        getConfig().set("duration", duration);
        getConfig().set("choosers", new ArrayList<>(choosers));
        for (Flag f : List.of(red, blue)) {
            if (f.block == null) continue;
            getConfig().set("flags." + f.id, f.block.getWorld().getName() + ";" + f.block.getBlockX()
                    + ";" + f.block.getBlockY() + ";" + f.block.getBlockZ());
        }
        saveConfig();
    }
}
