package bettervanish

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Container
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.*
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.player.*
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
import java.io.File
import java.util.*

class BetterVanish : JavaPlugin(), Listener {

    private val vanished: MutableSet<UUID> = HashSet()
    private val lastLocations: MutableMap<UUID, Location> = HashMap()
    private val actionBarTasks: MutableMap<UUID, Int> = HashMap()
    private lateinit var storageFile: File
    private lateinit var storageConfig: YamlConfiguration

    private val Player.isVanished: Boolean
        get() = vanished.contains(this.uniqueId)

    override fun onEnable() {
        if (!dataFolder.exists()) dataFolder.mkdirs()
        storageFile = File(dataFolder, "vanished.yml")
        if (!storageFile.exists()) storageFile.createNewFile()
        storageConfig = YamlConfiguration.loadConfiguration(storageFile)
        loadVanished()

        server.pluginManager.registerEvents(this, this)
        server.onlinePlayers.forEach(::updateVanishedPlayerVisibility)

        getCommand("vanish")?.setExecutor { sender, _, _, _ ->
            if (sender !is Player) {
                sender.sendMessage(Component.text("This command can only be used by players.", NamedTextColor.RED))
                return@setExecutor true
            }
            if (!sender.hasPermission("bettervanish.use")) {
                sender.sendMessage(Component.text("You do not have permission to use this command.", NamedTextColor.RED))
                return@setExecutor true
            }

            val isNowVanished = toggleVanish(sender)
            val message = if (isNowVanished) {
                Component.text("You are now vanished.", NamedTextColor.GREEN)
            } else {
                Component.text("You are no longer vanished.", NamedTextColor.RED)
            }
            sender.sendMessage(Component.text("[Vanish] ", NamedTextColor.AQUA).append(message))
            true
        }
    }

    override fun onDisable() {
        saveVanished()
        actionBarTasks.values.forEach(server.scheduler::cancelTask)
        actionBarTasks.clear()
        server.onlinePlayers.filter { it.isVanished }.forEach(::removeVanishEffects)
    }

    private fun loadVanished() {
        storageConfig.getStringList("vanished").mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() }
            .forEach(vanished::add)
    }

    private fun saveVanished() {
        storageConfig.set("vanished", vanished.map(UUID::toString))
        storageConfig.save(storageFile)
    }

    private fun toggleVanish(player: Player): Boolean {
        val id = player.uniqueId
        return if (vanished.contains(id)) {
            vanished.remove(id)
            removeVanishEffects(player)
            lastLocations.remove(id)?.let { player.teleport(it) }
            false
        } else {
            vanished.add(id)
            lastLocations[id] = player.location.clone()
            applyVanishEffects(player)
            true
        }.also { saveVanished() }
    }

    private fun applyVanishEffects(player: Player) {
        player.addPotionEffect(PotionEffect(PotionEffectType.NIGHT_VISION, -1, 0, false, false, false))
        player.allowFlight = true
        player.isFlying = true
        player.isCollidable = false
        player.isSilent = true

        updatePlayerList(player, true)
        updateVanishedPlayerVisibility(player)
        startActionBarTask(player)
    }

    private fun removeVanishEffects(player: Player) {
        player.removePotionEffect(PotionEffectType.NIGHT_VISION)
        if (player.gameMode != GameMode.CREATIVE && player.gameMode != GameMode.SPECTATOR) {
            player.allowFlight = false
            player.isFlying = false
        }
        player.isCollidable = true
        player.isSilent = false

        updatePlayerList(player, false)
        showToAll(player)
        stopActionBarTask(player)
    }

    private fun updateVanishedPlayerVisibility(player: Player) {
        if (player.isVanished) {
            hideFromAll(player)
        } else {
            Bukkit.getOnlinePlayers().filter { it.isVanished }.forEach { player.hidePlayer(this, it) }
        }
    }

    private fun startActionBarTask(player: Player) {
        actionBarTasks[player.uniqueId] = server.scheduler.scheduleSyncRepeatingTask(this, {
            if (player.isVanished) {
                val component = Component.text("You are currently vanished", NamedTextColor.GREEN, TextDecoration.BOLD)
                player.sendActionBar(component)
            } else {
                stopActionBarTask(player)
            }
        }, 0L, 40L)
    }

    private fun stopActionBarTask(player: Player) {
        actionBarTasks.remove(player.uniqueId)?.let(server.scheduler::cancelTask)
        player.sendActionBar(Component.empty())
    }

    private fun hideFromAll(player: Player) {
        Bukkit.getOnlinePlayers().forEach { other ->
            if (player != other && !other.hasPermission("bettervanish.see")) {
                other.hidePlayer(this, player)
            }
        }
    }

    private fun showToAll(player: Player) {
        Bukkit.getOnlinePlayers().forEach { it.showPlayer(this, player) }
    }

    private fun updatePlayerList(player: Player, isVanished: Boolean) {
        val displayName = Component.text(player.name)
        val vanishedTag = Component.text(" [Vanished]", NamedTextColor.DARK_RED)
        player.playerListName(if (isVanished) displayName.append(vanishedTag) else displayName)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onJoin(e: PlayerJoinEvent) {
        val player = e.player
        updateVanishedPlayerVisibility(player)

        if (player.isVanished) {
            e.joinMessage(null)
            applyVanishEffects(player)
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onQuit(e: PlayerQuitEvent) {
        if (e.player.isVanished) {
            e.quitMessage(null)
        }
    }

    @EventHandler
    fun onDamage(e: EntityDamageEvent) {
        if (e.entity is Player && (e.entity as Player).isVanished) {
            e.isCancelled = true
        }
    }

    @EventHandler
    fun onDamageByEntity(e: EntityDamageByEntityEvent) {
        if (e.damager is Player && (e.damager as Player).isVanished) {
            e.isCancelled = true
        }
    }

    @EventHandler
    fun onPickup(e: EntityPickupItemEvent) {
        if (e.entity is Player && (e.entity as Player).isVanished) {
            e.isCancelled = true
        }
    }

    @EventHandler
    fun onDrop(e: PlayerDropItemEvent) {
        if (e.player.isVanished) e.isCancelled = true
    }

    @EventHandler
    fun onTarget(e: EntityTargetEvent) {
        if (e.target is Player && (e.target as Player).isVanished) {
            e.isCancelled = true
        }
    }

    @EventHandler
    fun onBlockBreak(e: BlockBreakEvent) {
        if (e.player.isVanished) e.isCancelled = true
    }

    @EventHandler
    fun onBlockPlace(e: BlockPlaceEvent) {
        if (e.player.isVanished) e.isCancelled = true
    }

    @EventHandler
    fun onInventoryClick(e: InventoryClickEvent) {
        if (e.whoClicked is Player && (e.whoClicked as Player).isVanished && e.clickedInventory?.holder is Container) {
            e.isCancelled = true
        }
    }

    @EventHandler
    fun onPlayerInteract(e: PlayerInteractEvent) {
        if (!e.player.isVanished) return

        if (e.action == Action.RIGHT_CLICK_BLOCK && e.clickedBlock?.state is Container) {
            e.isCancelled = true
            val container = e.clickedBlock!!.state as Container
            val silentInventory = Bukkit.createInventory(null, container.inventory.size, Component.text("Silent Chest"))
            silentInventory.contents = container.inventory.contents
            e.player.openInventory(silentInventory)
            return
        }

        e.item?.type?.let {
            when (it) {
                Material.ENDER_PEARL, Material.SNOWBALL, Material.EGG, Material.TRIDENT,
                Material.BOW, Material.CROSSBOW, Material.POTION, Material.SPLASH_POTION,
                Material.LINGERING_POTION, Material.EXPERIENCE_BOTTLE -> e.isCancelled = true
                else -> {}
            }
        }
    }
}