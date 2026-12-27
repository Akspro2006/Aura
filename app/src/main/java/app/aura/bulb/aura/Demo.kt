package app.aura.bulb.aura

import android.content.Context
import app.aura.bulb.tuya.BulbState
import org.json.JSONObject

/** A pretend bulb for the demo. Its greeting was recorded from the real bulb software. */
object Demo {
    fun start(context: Context): BulbState = context.assets.open("demo.jsonl").bufferedReader().useLines { lines ->
        lines.map(::JSONObject).fold(BulbState()) { state, line -> state.mergeAura(line) }
    }

    /** Answers a request from [Tell] the way a bulb would. */
    fun answer(state: BulbState, request: JSONObject): BulbState {
        fun gone(what: String, id: Any) = state.mergeAura(JSONObject().put("gone", JSONObject().put(what, id)))
        request.optJSONObject("alarm")?.let { return if (it.has("does")) state.mergeAura(request) else gone("alarm", it.getInt("slot")) }
        request.optJSONObject("options")?.let { return state.mergeAura(request) }
        request.optJSONObject("effect")?.let { e ->
            val slot = e.getInt("slot")
            if (slot == 0) return state
            if (!e.has("shades")) return gone("effect", "own$slot").let { if (it.sceneId == "own$slot") it.copy(sceneId = it.scenes.first().id) else it }
            return state.mergeAura(JSONObject().put("effect", e.put("id", "own$slot").put("group", "own")))
        }
        request.optJSONObject("sleep")?.let { s ->
            val minutes = s.getInt("minutes")
            val rest = if (minutes == 0) null else app.aura.bulb.tuya.Rest("off", System.nanoTime() + minutes * 60_000_000_000)
            return state.copy(extras = state.extras?.copy(rest = rest))
        }
        return state
    }
}
