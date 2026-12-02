// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.manager.paper;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;
import xyz.gortex.gmcplugins.core.GCoreApi;

public final class ManagerPlugin extends JavaPlugin implements Listener {
    private final Map<UUID, Location> previous = new HashMap<>();
    private final Map<UUID, Request> incoming = new HashMap<>();
    private final Map<UUID, Object> teleporting = new HashMap<>();
    private ManagerStore store;
    private long requestLifetime;
    private int homeLimit;
    private int transferTimeout;
    private boolean moderation;

    @Override
    public void onEnable() {
        if (getServer().getServicesManager().load(GCoreApi.class) == null) {
            getLogger().severe("Отсутствует сервис G-Core.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        saveDefaultConfig();
        int seconds = getConfig().getInt("tpa-seconds", 60);
        homeLimit = getConfig().getInt("home-limit", 5);
        transferTimeout = getConfig().getInt("teleport-timeout-seconds", 10);
        if (!getConfig().isInt("tpa-seconds") || !getConfig().isInt("home-limit")
                || !getConfig().isInt("teleport-timeout-seconds")
                || seconds < 5 || seconds > 300 || homeLimit < 1 || homeLimit > 64
                || transferTimeout < 1 || transferTimeout > 30) {
            getLogger().severe("Проверьте tpa-seconds, home-limit и teleport-timeout-seconds.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        requestLifetime = TimeUnit.SECONDS.toNanos(seconds);
        moderation = getConfig().getBoolean("moderation.enabled");
        store = new ManagerStore(getDataFolder().toPath().resolve("data.properties"), loaded -> {
            if (!loaded) getLogger().severe("Не удалось загрузить data.properties.");
        });
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, () -> {
            store.tick();
            long now = System.nanoTime();
            incoming.values().removeIf(request -> now - request.expires >= 0);
        }, 1, 1);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String alias, String[] args) {
        String verb = command.getName().toLowerCase(Locale.ROOT);
        switch (verb) {
            case "gkick":
            case "gban":
            case "gunban":
            case "gmute":
            case "gunmute":
                return moderate(sender, verb, args);
            case "heal":
            case "feed":
                return restore(sender, verb, args);
            default:
                break;
        }
        if (!(sender instanceof Player)) {
            say(sender, "player-only", "Команда доступна игроку.");
            return true;
        }
        Player player = (Player) sender;
        UUID id = player.getUniqueId();
        String name = args.length == 1 ? args[0].toLowerCase(Locale.ROOT) : "home";
        switch (verb) {
            case "spawn":
            case "setspawn":
                if (args.length != 0) return false;
                String spawn = "spawn." + player.getWorld().getUID();
                if ("setspawn".equals(verb)) {
                    storePosition(player, spawn);
                } else {
                    Map<String, String> saved = store.snapshot();
                    if (saved != null && !saved.containsKey(spawn)) {
                        teleport(player, player.getWorld().getSpawnLocation());
                    } else {
                        goTo(player, spawn);
                    }
                }
                return true;
            case "home":
            case "sethome":
            case "delhome":
                if (args.length > 1 || !validName(name)) return false;
                return home(player, verb, name);
            case "warp":
            case "setwarp":
            case "delwarp":
                if (args.length != 1 || !validName(name)) return false;
                if ("setwarp".equals(verb)) storePosition(player, "warp." + name);
                else if ("delwarp".equals(verb)) persist(player, "warp." + name, null, null);
                else goTo(player, "warp." + name);
                return true;
            case "back":
                if (args.length != 0) return false;
                teleport(player, previous.get(id));
                return true;
            case "tpa":
                if (args.length != 1) return false;
                request(player, args[0]);
                return true;
            case "tpaccept":
            case "tpdeny":
                if (args.length != 0) return false;
                answer(player, "tpaccept".equals(verb));
                return true;
            case "msg":
                if (args.length < 2) return false;
                message(player, args);
                return true;
            default:
                return false;
        }
    }

    private boolean home(Player player, String verb, String name) {
        String prefix = "home." + player.getUniqueId() + ".";
        String key = prefix + name;
        if ("home".equals(verb)) {
            goTo(player, key);
        } else if ("delhome".equals(verb)) {
            persist(player, key, null, null);
        } else {
            Map<String, String> saved = store.snapshot();
            if (saved != null && !saved.containsKey(key)
                    && saved.keySet().stream().filter(entry -> entry.startsWith(prefix)).count() >= homeLimit) {
                say(player, "home-limit", "Достигнут лимит домашних точек.");
            } else {
                storePosition(player, key);
            }
        }
        return true;
    }

    private static boolean validName(String name) {
        return name.matches("[a-z0-9_-]{1,32}");
    }

    private void storePosition(Player player, String key) {
        persist(player, key, SavedPosition.encode(player.getLocation()), null);
    }

    private void persist(CommandSender sender, String key, String value, Runnable after) {
        if (!store.change(key, value, success -> {
            if (success) {
                say(sender, "saved", "Изменения сохранены.");
                if (after != null) after.run();
            } else {
                say(sender, "save-failed", "Не удалось записать изменения.");
            }
        })) {
            say(sender, "busy", "Хранилище занято или недоступно.");
        }
    }

    private void goTo(Player player, String key) {
        Map<String, String> saved = store.snapshot();
        if (saved == null) {
            say(player, "busy", "Хранилище занято или недоступно.");
        } else {
            teleport(player, SavedPosition.decode(getServer(), saved.get(key)));
        }
    }

    private void teleport(Player player, Location destination) {
        World world = destination == null ? null : destination.getWorld();
        if (world == null || !world.getWorldBorder().isInside(destination)) {
            say(player, "missing-position", "Точка назначения недоступна.");
            return;
        }
        UUID id = player.getUniqueId();
        Object token = new Object();
        if (teleporting.size() >= 256 || teleporting.putIfAbsent(id, token) != null) {
            say(player, "already-moving", "Телепортация уже выполняется.");
            return;
        }
        int x = destination.getBlockX() >> 4;
        int z = destination.getBlockZ() >> 4;
        org.bukkit.scheduler.BukkitTask timeout = getServer().getScheduler().runTaskLater(this, () -> {
            if (teleporting.remove(id, token)) say(player, "move-failed", "Телепортация не выполнена.");
        }, transferTimeout * 20L);
        world.getChunkAtAsync(x, z, false).whenComplete((chunk, failure) -> {
            try {
                getServer().getScheduler().runTask(this, () -> {
                    if (!teleporting.remove(id, token)) return;
                    timeout.cancel();
                    Location origin = player.getLocation();
                    if (failure == null && chunk != null && world.isChunkLoaded(x, z) && player.isOnline()
                            && !player.isDead() && world.getWorldBorder().isInside(destination)
                            && player.teleport(destination, TeleportCause.COMMAND)
                            && atDestination(player.getLocation(), destination)) {
                        previous.put(id, origin);
                        say(player, "moved", "Телепортация выполнена.");
                    } else {
                        say(player, "move-failed", "Телепортация не выполнена.");
                    }
                });
            } catch (IllegalPluginAccessException stopped) {
                if (isEnabled()) throw stopped;
            }
        });
    }

    private static boolean atDestination(Location actual, Location requested) {
        return requested.getWorld().equals(actual.getWorld()) && requested.getBlockX() == actual.getBlockX()
                && requested.getBlockY() == actual.getBlockY() && requested.getBlockZ() == actual.getBlockZ();
    }

    private void request(Player player, String name) {
        Player target = getServer().getPlayerExact(name);
        if (target == null || target.getUniqueId().equals(player.getUniqueId())
                || incoming.size() >= 512 || incoming.containsKey(target.getUniqueId())
                || incoming.values().stream().anyMatch(req -> req.sender.equals(player.getUniqueId()))) {
            say(player, "request-unavailable", "Запрос недоступен.");
            return;
        }
        incoming.put(target.getUniqueId(), new Request(player.getUniqueId(), System.nanoTime() + requestLifetime));
        say(player, "request-sent", "Запрос отправлен.");
        target.sendMessage(text("request-received", "{player} просит телепортацию. /tpaccept или /tpdeny")
                .replace("{player}", player.getName()));
    }

    private void answer(Player target, boolean accept) {
        Request request = incoming.remove(target.getUniqueId());
        Player player = request == null ? null : getServer().getPlayer(request.sender);
        if (player == null || System.nanoTime() - request.expires >= 0) {
            say(target, "request-missing", "Активного запроса нет.");
        } else if (accept && player.hasPermission("gmanager.tpa")) {
            teleport(player, target.getLocation());
        } else {
            say(player, "request-denied", "Запрос отклонён.");
        }
    }

    private void message(Player player, String[] args) {
        if (isMuted(player)) {
            say(player, "muted", "Вам запрещено писать в чат.");
            return;
        }
        Player target = getServer().getPlayerExact(args[0]);
        if (target == null) {
            say(player, "missing-player", "Игрок не найден.");
            return;
        }
        String content = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        String line = text("private-message", "[{from} → {to}] {message}").replace("{from}", player.getName())
                .replace("{to}", target.getName()).replace("{message}", content);
        target.sendMessage(line);
        if (!target.equals(player)) player.sendMessage(line);
    }

    @SuppressWarnings("deprecation")
    private boolean restore(CommandSender sender, String verb, String[] args) {
        if (args.length > 1) return false;
        Player target = args.length == 1 ? getServer().getPlayerExact(args[0])
                : sender instanceof Player ? (Player) sender : null;
        if (target == null || target.isDead()) {
            say(sender, "missing-player", "Игрок не найден.");
        } else if ("heal".equals(verb)) {
            target.setHealth(target.getMaxHealth());
            say(sender, "restored", "Состояние игрока восстановлено.");
        } else {
            target.setFoodLevel(20);
            target.setSaturation(5);
            say(sender, "restored", "Состояние игрока восстановлено.");
        }
        return true;
    }

    private boolean moderate(CommandSender sender, String verb, String[] args) {
        if (!moderation) {
            say(sender, "moderation-disabled", "Модерация G-Manager отключена.");
            return true;
        }
        if (args.length != 1) return false;
        if ("gunban".equals(verb) || "gunmute".equals(verb)) {
            try {
                UUID id = UUID.fromString(args[0]);
                persist(sender, ("gunban".equals(verb) ? "ban." : "mute.") + id, null, null);
            } catch (IllegalArgumentException invalid) {
                return false;
            }
            return true;
        }
        Player target = getServer().getPlayerExact(args[0]);
        if (target == null) {
            say(sender, "missing-player", "Игрок не найден.");
            return true;
        }
        if ("gkick".equals(verb)) {
            target.kickPlayer(text("kicked", "Вы отключены оператором."));
        } else if ("gban".equals(verb)) {
            persist(sender, "ban." + target.getUniqueId(), "1",
                    () -> target.kickPlayer(text("banned", "Вход заблокирован оператором.")));
        } else {
            persist(sender, "mute." + target.getUniqueId(), "1", null);
        }
        return true;
    }

    private boolean isMuted(Player player) {
        Map<String, String> saved = store.snapshot();
        return moderation && (saved == null || saved.containsKey("mute." + player.getUniqueId()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void chat(AsyncPlayerChatEvent event) {
        if (isMuted(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void login(PlayerLoginEvent event) {
        Map<String, String> saved = store.snapshot();
        if (moderation && event.getResult() == PlayerLoginEvent.Result.ALLOWED) {
            if (saved == null) {
                event.disallow(PlayerLoginEvent.Result.KICK_OTHER, text("busy", "Хранилище занято или недоступно."));
            } else if (saved.containsKey("ban." + event.getPlayer().getUniqueId())) {
                event.disallow(PlayerLoginEvent.Result.KICK_BANNED, text("banned", "Вход заблокирован оператором."));
            }
        }
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        incoming.remove(id);
        incoming.values().removeIf(request -> request.sender.equals(id));
        previous.remove(id);
        teleporting.remove(id);
    }

    @Override
    public void onDisable() {
        if (store != null) store.stop();
    }

    private void say(CommandSender sender, String key, String fallback) {
        sender.sendMessage(text(key, fallback));
    }

    private String text(String key, String fallback) {
        return getConfig().getString("messages." + key, fallback);
    }

    private static final class Request {
        private final UUID sender;
        private final long expires;

        private Request(UUID sender, long expires) {
            this.sender = sender;
            this.expires = expires;
        }
    }
}
