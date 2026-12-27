package app.aura.bulb

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.aura.bulb.aura.AuraLink
import app.aura.bulb.tuya.BulbLink
import app.aura.bulb.tuya.SavedBulb
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.IOException

/** Quick settings tile: shows whether the bulb is on, and switches it without opening the app. */
class BulbTile : TileService() {
    private val scope = MainScope()
    private var job: Job? = null

    override fun onStartListening() = ask { if (it.ours) AuraLink.isOn(it) else BulbLink.isOn(it) }

    override fun onClick() = ask { if (it.ours) AuraLink.toggle(it) else BulbLink.toggle(it) }

    private fun ask(request: suspend (SavedBulb) -> Boolean) {
        val bulb = Store(this).bulb
        if (bulb?.controllable != true) return show(Tile.STATE_UNAVAILABLE)
        val previous = job
        job = scope.launch {
            previous?.join() // The bulb handles one connection at a time.
            show(
                try {
                    if (request(bulb)) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                } catch (_: IOException) {
                    Tile.STATE_INACTIVE
                }
            )
        }
    }

    private fun show(state: Int) {
        qsTile?.apply { this.state = state; updateTile() }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
