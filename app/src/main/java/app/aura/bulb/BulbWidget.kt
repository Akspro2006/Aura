package app.aura.bulb

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.aura.bulb.aura.AuraLink
import app.aura.bulb.tuya.BulbLink
import app.aura.bulb.tuya.Change
import app.aura.bulb.tuya.Hsv
import app.aura.bulb.tuya.SavedBulb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.IOException

/** Home screen widget: switches the bulb and sets three kinds of light without opening the app. */
class BulbWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = show(context, null)

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != SWITCH && action !in LOOKS) return super.onReceive(context, intent)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val bulb = Store(context).bulb
                if (bulb?.controllable != true) draw(context, null, "Open Aura to connect a bulb")
                else show(context, request(bulb, LOOKS[action]))
            } catch (_: IOException) {
                draw(context, null, "Can't reach the bulb")
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun request(bulb: SavedBulb, look: Change?): Boolean = when {
        look == null -> if (bulb.ours) AuraLink.toggle(bulb) else BulbLink.toggle(bulb)
        else -> if (bulb.ours) AuraLink.set(bulb, look) else BulbLink.set(bulb, look)
    }

    companion object {
        private const val SWITCH = "app.aura.bulb.SWITCH"
        private val LOOKS = mapOf<String?, Change>(
            "app.aura.bulb.BRIGHT" to Change.White(1f, null),
            "app.aura.bulb.COSY" to Change.Colour(Hsv(28f, 0.85f, 0.7f)),
            "app.aura.bulb.NIGHT" to Change.Colour(Hsv(24f, 1f, 0.12f)),
        )

        /** [on] is null when nobody has asked the bulb yet. */
        fun show(context: Context, on: Boolean?) = draw(context, on, when (on) { null -> "Tap to switch"; true -> "On"; false -> "Off" })

        private fun draw(context: Context, on: Boolean?, text: String) {
            AppWidgetManager.getInstance(context)?.updateAppWidget(ComponentName(context, BulbWidget::class.java), views(context, on, text))
        }

        internal fun views(context: Context, on: Boolean?, text: String): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget)
            views.setTextViewText(R.id.widget_state, text)
            views.setInt(R.id.widget_bulb, "setColorFilter", context.getColor(if (on == true) R.color.lit else R.color.soft))
            fun onTap(view: Int, action: String) {
                val intent = Intent(context, BulbWidget::class.java).setAction(action)
                views.setOnClickPendingIntent(view, PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            onTap(R.id.widget_switch, SWITCH)
            onTap(R.id.widget_bright, "app.aura.bulb.BRIGHT")
            onTap(R.id.widget_cosy, "app.aura.bulb.COSY")
            onTap(R.id.widget_night, "app.aura.bulb.NIGHT")
            return views
        }
    }
}
