package io.github.keplersj.selkie.platform

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.keplersj.selkie.MainActivity
import io.github.keplersj.selkie.R
import io.github.keplersj.selkie.engine.EngineEnv
import io.github.keplersj.selkie.service.RunRecord
import io.github.keplersj.selkie.service.SessionService
import io.github.keplersj.selkie.service.decodeRunRecords
import java.io.File

/**
 * The Quick Settings tile's rules: one tile for one container, labelled with its name. A tap opens
 * Selkie to start it, or to confirm stopping it; the tile itself changes nothing, so a container never
 * stops from a slip of the thumb in the shade.
 */
object ContainerTile {
    /** Android cuts a tile's label off after about this many characters. */
    const val MAX_LABEL = 18

    /** The preference that holds the container the user chose for the tile. */
    const val KEY_CONTAINER = "tile.container"

    enum class State { Running, Stopped, Missing }

    /** What the tile shows. */
    data class Look(val label: String, val subtitle: String, val state: State)

    enum class Tap { Start, ConfirmStop, Open }

    fun label(container: String): String =
        if (container.length <= MAX_LABEL) container else container.take(MAX_LABEL - 1) + "…"

    fun look(container: String, exists: Boolean, running: RunRecord?): Look = when {
        !exists -> Look(label(container), "Not set up", State.Missing)
        running != null -> Look(label(container), "Running", State.Running)
        else -> Look(label(container), "Stopped", State.Stopped)
    }

    fun tap(state: State): Tap = when (state) {
        State.Running -> Tap.ConfirmStop
        State.Stopped -> Tap.Start
        State.Missing -> Tap.Open
    }

    /** What stopping [r] closes, for the confirmation: `its desktop and its 2 terminals`. */
    fun closes(r: RunRecord): String = listOfNotNull(
        when {
            !r.desktop -> null
            r.appName != null -> r.appName
            else -> "its desktop"
        },
        when (r.terminals) {
            0 -> null
            1 -> "its terminal"
            else -> "its ${r.terminals} terminals"
        },
    ).joinToString(" and ").ifEmpty { "what it is running" }

    /** The tile's container: the one chosen in Settings, else the one Selkie last showed. */
    fun container(chosen: String?, selected: String?): String =
        listOf(chosen, selected).firstOrNull { it != null && EngineEnv.isValidContainerName(it) } ?: EngineEnv.DEFAULT_CONTAINER

    /** Whether droidc has [container] on disk, by its layout: no engine start for a glance at the shade. */
    fun exists(droidcRoot: File, container: String): Boolean {
        val dir = if (container == EngineEnv.DEFAULT_CONTAINER) droidcRoot else File(droidcRoot, "containers/$container")
        return File(dir, "deployments").list().orEmpty().isNotEmpty()
    }
}

/** The tile. It reads what runs from the record the service keeps, so the service needn't be up. */
class ContainerTileService : TileService() {
    private fun prefs() = getSharedPreferences(SessionService.PREFS, Context.MODE_PRIVATE)

    private fun container(): String = prefs().let {
        ContainerTile.container(it.getString(ContainerTile.KEY_CONTAINER, null), it.getString(SessionService.KEY_CONTAINER, null))
    }

    private fun running(container: String): RunRecord? =
        decodeRunRecords(prefs().getString(SessionService.KEY_RUNNING, null)).firstOrNull { it.container == container }

    private fun look(): ContainerTile.Look {
        val name = container()
        val exists = runCatching { ContainerTile.exists(File(filesDir.canonicalFile, "droidc"), name) }.getOrDefault(false)
        return ContainerTile.look(name, exists, running(name))
    }

    override fun onStartListening() {
        val tile = qsTile ?: return
        val look = look()
        tile.label = look.label
        tile.subtitle = "${look.subtitle} · Selkie"
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        tile.state = when (look.state) {
            ContainerTile.State.Running -> Tile.STATE_ACTIVE
            ContainerTile.State.Stopped -> Tile.STATE_INACTIVE
            ContainerTile.State.Missing -> Tile.STATE_INACTIVE
        }
        tile.contentDescription = "${look.label}, ${look.subtitle}"
        tile.updateTile()
    }

    override fun onClick() {
        val name = container()
        val action = when (ContainerTile.tap(look().state)) {
            ContainerTile.Tap.Start -> MainActivity.ACTION_TILE_START
            ContainerTile.Tap.ConfirmStop -> MainActivity.ACTION_TILE_STOP
            ContainerTile.Tap.Open -> Intent.ACTION_MAIN
        }
        val open = Intent(this, MainActivity::class.java).setAction(action)
            .putExtra(MainActivity.EXTRA_CONTAINER, name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // Starting or stopping a container is not for whoever picks up a locked phone.
        val go = Runnable {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                startActivityAndCollapse(PendingIntent.getActivity(this, name.hashCode(), open,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            else @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated") startActivityAndCollapse(open)
        }
        if (isLocked) unlockAndRun(go) else go.run()
    }

    companion object {
        /** Asks Android to read the tile again, after what runs or the chosen container changed. */
        fun refresh(context: Context) {
            runCatching { requestListeningState(context, ComponentName(context, ContainerTileService::class.java)) }
        }
    }
}
