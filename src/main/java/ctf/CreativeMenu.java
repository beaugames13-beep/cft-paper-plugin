package ctf;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class CreativeMenu implements Listener {
    private static final String CODE = "1985";
    private static final int OPEN_SLOT = 0; // crafting result box, top right
    // Keypad positions for the digits 0 to 9.
    private static final int[] KEYS = {40, 12, 13, 14, 21, 22, 23, 30, 31, 32};

    private static final class Menu implements InventoryHolder {
        final boolean keypad;
        final int page;
        String typed = "";
        boolean books;
        String search = "";
        Inventory inventory;
        Menu(boolean keypad, int page) { this.keypad = keypad; this.page = page; }
        @Override
        public Inventory getInventory() { return inventory; }
    }

    private final JavaPlugin plugin;
    // Players about to type a search, and whether they were on the books tab.
    private final Map<UUID, Boolean> searching = new ConcurrentHashMap<>();

    private record Entry(String name, ItemStack stack) {}

    private List<Entry> entries(boolean books, String search) {
        List<Entry> list = new ArrayList<>();
        if (books) {
            for (Enchantment ench : Registry.ENCHANTMENT) {
                String name = ench.getKey().getKey().replace('_', ' ');
                for (int level = 1; level <= ench.getMaxLevel(); level++) {
                    ItemStack book = new ItemStack(Material.ENCHANTED_BOOK);
                    EnchantmentStorageMeta meta = (EnchantmentStorageMeta) book.getItemMeta();
                    meta.addStoredEnchant(ench, level, true);
                    book.setItemMeta(meta);
                    list.add(new Entry(name + " " + level, book));
                }
            }
        } else {
            for (Material m : Material.values()) {
                if (m.isLegacy() || m.isAir() || !m.isItem()) continue;
                list.add(new Entry(m.name().toLowerCase(Locale.ROOT).replace('_', ' '), new ItemStack(m)));
            }
        }
        list.removeIf(entry -> !entry.name().contains(search));
        return list;
    }

    CreativeMenu(JavaPlugin plugin) { this.plugin = plugin; }

    private static ItemStack named(Material type, String name, int amount) {
        ItemStack item = new ItemStack(type, amount);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        item.setItemMeta(meta);
        return item;
    }

    // Off for everyone until added with /menuaccess.
    private boolean allowed(Player p) {
        return plugin.getConfig().getStringList("menu-players").contains(p.getName().toLowerCase(Locale.ROOT));
    }

    private void openKeypad(Player p) {
        Menu menu = new Menu(true, 0);
        menu.inventory = Bukkit.createInventory(menu, 54, "Enter password");
        for (int digit = 0; digit < 10; digit++) {
            menu.inventory.setItem(KEYS[digit],
                    named(Material.STONE_BUTTON, ChatColor.YELLOW + "" + digit, Math.max(1, digit)));
        }
        p.openInventory(menu.inventory);
    }

    private void openItems(Player p, int page, boolean books, String search) {
        List<Entry> list = entries(books, search);
        int pages = Math.max(1, (list.size() + 44) / 45);
        Menu menu = new Menu(false, Math.floorMod(page, pages));
        menu.books = books;
        menu.search = search;
        menu.inventory = Bukkit.createInventory(menu, 54,
                (books ? "Books " : "Items ") + (menu.page + 1) + "/" + pages);
        for (int i = 0; i < 45 && menu.page * 45 + i < list.size(); i++) {
            menu.inventory.setItem(i, list.get(menu.page * 45 + i).stack());
        }
        menu.inventory.setItem(45, named(Material.ARROW, "Previous page", 1));
        menu.inventory.setItem(47, named(Material.COMPASS,
                search.isEmpty() ? "Search" : "Search: " + search + " (right click to clear)", 1));
        menu.inventory.setItem(49, named(Material.BARRIER, "Close", 1));
        menu.inventory.setItem(51, named(books ? Material.CHEST : Material.ENCHANTED_BOOK,
                books ? "Show items" : "Show enchanted books", 1));
        menu.inventory.setItem(53, named(Material.ARROW, "Next page", 1));
        p.openInventory(menu.inventory);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent e) {
        Player p = e.getPlayer();
        Boolean books = searching.remove(p.getUniqueId());
        if (books == null) return;
        e.setCancelled(true);
        String typed = e.getMessage().trim().toLowerCase(Locale.ROOT).replace('_', ' ');
        later(() -> openItems(p, 0, books, typed.equals("cancel") ? "" : typed));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        searching.remove(e.getPlayer().getUniqueId());
    }

    // Menus can't be opened or closed inside a click event, so wait one tick.
    private void later(Runnable task) { Bukkit.getScheduler().runTask(plugin, task); }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Inventory top = e.getView().getTopInventory();

        if (!(top.getHolder() instanceof Menu menu)) {
            boolean ownInventory = top.getType() == InventoryType.CRAFTING;
            if (ownInventory && e.getRawSlot() == OPEN_SLOT && p.getGameMode() == GameMode.SURVIVAL && allowed(p)
                    && (e.getCurrentItem() == null || e.getCurrentItem().getType().isAir())
                    && e.getCursor().getType().isAir()) {
                e.setCancelled(true);
                later(() -> openKeypad(p));
            }
            return;
        }

        e.setCancelled(true);
        int slot = e.getRawSlot();
        if (slot < 0 || slot >= 54) return;

        if (menu.keypad) {
            for (int digit = 0; digit < 10; digit++) {
                if (KEYS[digit] != slot || menu.typed.length() >= CODE.length()) continue;
                menu.typed += digit;
                menu.inventory.setItem(menu.typed.length() + 1, named(Material.PAPER, "*", 1));
                if (menu.typed.length() < CODE.length()) return;
                if (menu.typed.equals(CODE)) {
                    later(() -> openItems(p, 0, false, ""));
                } else {
                    p.sendMessage(ChatColor.RED + "Wrong password");
                    later(p::closeInventory);
                }
                return;
            }
            return;
        }

        if (slot == 45) later(() -> openItems(p, menu.page - 1, menu.books, menu.search));
        else if (slot == 53) later(() -> openItems(p, menu.page + 1, menu.books, menu.search));
        else if (slot == 51) later(() -> openItems(p, 0, !menu.books, ""));
        else if (slot == 49) later(p::closeInventory);
        else if (slot == 47 && e.isRightClick()) later(() -> openItems(p, 0, menu.books, ""));
        else if (slot == 47) {
            searching.put(p.getUniqueId(), menu.books);
            p.sendMessage(ChatColor.YELLOW + "Type your search in chat, or type cancel");
            later(p::closeInventory);
        } else if (slot < 45 && e.getCurrentItem() != null) {
            ItemStack copy = e.getCurrentItem().clone();
            copy.setAmount(e.isRightClick() ? 1 : copy.getMaxStackSize());
            p.getInventory().addItem(copy);
        }
    }

    // Sneak + swap hands (Shift + F by default) also opens the keypad.
    @EventHandler
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        if (!p.isSneaking() || p.getGameMode() != GameMode.SURVIVAL || !allowed(p)) return;
        e.setCancelled(true);
        openKeypad(p);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }
}
