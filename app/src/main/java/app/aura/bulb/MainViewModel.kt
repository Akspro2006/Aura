package app.aura.bulb

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.aura.bulb.aura.AuraLink
import app.aura.bulb.aura.AuraWire
import app.aura.bulb.aura.BulbImage
import app.aura.bulb.aura.BulbSetup
import app.aura.bulb.aura.Demo
import app.aura.bulb.aura.Locked
import app.aura.bulb.aura.Linked
import app.aura.bulb.aura.Microphone
import app.aura.bulb.aura.MusicLight
import app.aura.bulb.aura.NotJoined
import app.aura.bulb.aura.Owner
import app.aura.bulb.aura.Relay
import app.aura.bulb.aura.RelayStatus
import app.aura.bulb.aura.Tell
import app.aura.bulb.aura.WifiChoice
import app.aura.bulb.aura.mergeAura
import app.aura.bulb.aura.paletteOf
import app.aura.bulb.tuya.Alarm
import app.aura.bulb.tuya.BulbLink
import app.aura.bulb.tuya.BulbState
import app.aura.bulb.tuya.Change
import app.aura.bulb.tuya.Connection
import app.aura.bulb.tuya.Discovery
import app.aura.bulb.tuya.Extras
import app.aura.bulb.tuya.FoundBulb
import app.aura.bulb.tuya.Hsv
import app.aura.bulb.tuya.Link
import app.aura.bulb.tuya.Region
import app.aura.bulb.tuya.SavedBulb
import app.aura.bulb.tuya.Scene
import app.aura.bulb.tuya.TuyaCloud
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import kotlin.math.roundToInt

enum class Screen { HOME, FIND, KEY, VOICE, NEW_BULB, WIRES, MAKER, MUSIC, SCHEDULE, ALARM, SETTINGS }

enum class Step { START, JOINING, SCANNING, CHOOSE, TRYING, FINDING }

/** Progress of giving a new bulb its Wi-Fi details. */
data class NewBulbUi(val step: Step = Step.START, val networks: List<WifiChoice> = emptyList(), val error: String? = null)

/** Progress of finding out which wire lights which colour. [wire] is null until the first one is lit. */
data class WiresUi(val wire: Int? = null, val known: Map<String, Int> = emptyMap(), val error: String? = null)

/** An effect being made. [slot] is where the bulb keeps it, or null while it is new. */
data class Draft(val slot: Int?, val effect: Scene)

data class MusicUi(val on: Boolean = false, val sensitivity: Float = 0.5f, val error: String? = null)

/** [newer] is the version that comes with this app, if the bulb has an older one. [progress] runs from 0 to 1. */
data class UpdateUi(val newer: String? = null, val progress: Float? = null, val done: Boolean = false, val error: String? = null)

/** What the relay for Google Home and SmartThings says. [online] is null until it has answered. */
data class RelayUi(
    val joined: Boolean = false,
    val busy: Boolean = false,
    /** Whether the relay knows this bulb and hears from it. */
    val known: Boolean = false,
    val online: Boolean? = null,
    val services: List<Linked> = emptyList(),
    val code: String? = null,
    val codeUntil: Long = 0,
    val error: String? = null,
)

data class UiState(
    val screen: Screen = Screen.HOME,
    val bulb: SavedBulb? = null,
    val light: BulbState = BulbState(),
    val link: Link = Link.CONNECTING,
    val demo: Boolean = false,
    val found: List<FoundBulb> = emptyList(),
    val favourites: List<Hsv> = emptyList(),
    val keyBusy: Boolean = false,
    val keyError: String? = null,
    val findError: String? = null,
    val newBulb: NewBulbUi = NewBulbUi(),
    val wires: WiresUi = WiresUi(),
    val draft: Draft? = null,
    val alarm: Alarm? = null,
    val music: MusicUi = MusicUi(),
    val update: UpdateUi = UpdateUi(),
    val relay: RelayUi = RelayUi(),
    /** The version of the bulb software that comes with this app, if this bulb could have it. */
    val offer: String? = null,
    /** Why the last request could not be carried out. */
    val problem: String? = null,
)

/** The answer for a wire that lights nothing. */
const val NOTHING = "nothing"

/** How many of each the bulb can keep. */
const val ALARMS = 8
const val OWN_EFFECTS = 8

/** Cuts a name to what the bulb has room for, without splitting a character. */
fun fitting(name: String, bytes: Int): String {
    var end = name.length
    while (name.substring(0, end).toByteArray().size > bytes) end = name.offsetByCodePoints(end, -1)
    return name.substring(0, end)
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val state = MutableStateFlow(
        store.bulb.let { UiState(if (it == null) Screen.FIND else Screen.HOME, it, favourites = store.favourites) }
    )
    val ui = state.asStateFlow()

    private var link: Connection? = null
    private var linkJob: Job? = null
    private var listenJob: Job? = null
    private var setupJob: Job? = null
    private var musicJob: Job? = null
    private var previewJob: Job? = null
    private var wifiAnswers = Channel<Pair<String, String>>()
    private var wireAnswers = Channel<String>()
    private var visible = false
    @Volatile private var touchedAt = System.nanoTime() - 1_000_000_000

    /** The bulb connection and the announcement listener only run while the app is on screen. */
    fun start() {
        visible = true
        relink()
        listenJob = viewModelScope.launch { announcements().collect(::onFound) }
    }

    /** This phone as the owner of its bulbs. Tests replace this. */
    internal var ownerSecret: () -> String = { store.ownerSecret }
    private val owner by lazy { Owner(Owner.bytes(ownerSecret())) }

    /** A connection for the jobs that only an owner may do. */
    private fun manage(bulb: SavedBulb) = BulbSetup(AuraWire(bulb.ip, bulbPort, timeout = SETUP_TIMEOUT)).also { unlock(it) }

    private fun unlock(setup: BulbSetup) = try { setup.unlock(owner) } catch (e: IOException) { setup.close(); throw e }

    /** Bulbs that say they are there. Tests replace this. */
    internal var announcements: () -> Flow<FoundBulb> = { Discovery.listen(getApplication()) }

    fun stop() {
        visible = false
        musicJob?.cancel()
        linkJob?.cancel()
        listenJob?.cancel()
        if (state.value.link == Link.ONLINE) BulbWidget.show(getApplication(), state.value.light.on)
    }

    private fun relink() {
        linkJob?.cancel()
        link = null
        val bulb = state.value.bulb ?: return
        if (!visible) return
        val onLink = { l: Link -> state.update { it.copy(link = l) } }
        val next = if (bulb.ours) AuraLink(bulb, bulbPort, ::onLines, onLink) { owner }
        else BulbLink(bulb, onReport = { r -> onReport { it.merge(r) } }, onLink = onLink)
        link = next
        linkJob = viewModelScope.launch(Dispatchers.IO) { next.run() }
    }

    private fun moving() = System.nanoTime() - touchedAt < 700_000_000

    private fun onLines(lines: List<JSONObject>) {
        // Only the state can fight with a moving finger. The link asks for it again once the finger is still.
        val news = if (moving()) lines.filterNot { it.has("on") } else lines
        state.update { s -> s.copy(light = news.fold(s.light) { light, line -> light.mergeAura(line) }) }
        lines.firstOrNull { it.has("hello") }?.let(::offerUpdate)
    }

    private val image by lazy { BulbImage.load(getApplication()) }

    /** Bulbs from before 1.3.0 are updated in their settings, because they still need the wall switch. */
    private fun offerUpdate(hello: JSONObject) {
        val offer = image.version.takeIf { Owner.knownTo(hello) && image.newerThan(hello.getString("version")) }
        state.update { it.copy(offer = offer) }
    }

    private fun onReport(apply: (BulbState) -> BulbState) {
        // While a finger is moving, older reports would make the controls jump back.
        if (moving()) return
        state.update { it.copy(light = apply(it.light)) }
    }

    private fun onFound(bulb: FoundBulb) {
        state.update { s ->
            val known = s.found.any { it.id == bulb.id }
            s.copy(found = if (known) s.found.map { if (it.id == bulb.id) bulb else it } else s.found + bulb)
        }
        val mine = state.value.bulb ?: return
        if (mine.id == bulb.id && bulb.supported && (mine.ip != bulb.ip || mine.version != bulb.version)) {
            save(mine.copy(ip = bulb.ip, version = bulb.version)) // The router gave it a new address.
        }
    }

    private fun save(bulb: SavedBulb?) {
        store.bulb = bulb
        state.update {
            // Another bulb may have other colours, effects and abilities, so nothing of the last one may stay.
            val light = if (!it.demo && it.bulb?.id == bulb?.id) it.light else BulbState()
            it.copy(bulb = bulb, demo = false, link = Link.CONNECTING, light = light, offer = null)
        }
        relink()
    }

    // Controls

    private fun change(change: Change) {
        val now = state.value
        if (!now.demo && now.bulb?.controllable != true) return open(Screen.KEY)
        touchedAt = System.nanoTime()
        val turnOn = !now.light.on && change !is Change.Power
        state.update { it.copy(light = change.applyTo(it.light).let { l -> if (turnOn) l.copy(on = true) else l }) }
        if (!now.demo) link?.send(change, turnOn)
    }

    fun power(on: Boolean) = change(Change.Power(on))

    fun white(level: Float, warmth: Float? = state.value.light.warmth) = change(Change.White(level, warmth))

    /** Whole degrees and percent, so the colour a bulb reports back is exactly the one that was chosen. */
    fun colour(c: Hsv) {
        fun percent(f: Float, least: Int) = (f * 100).roundToInt().coerceIn(least, 100) / 100f
        change(Change.Colour(Hsv((c.h.roundToInt() % 360).toFloat(), percent(c.s, 0), percent(c.v, 5))))
    }

    fun scene(id: String, level: Float = state.value.light.brightness) = change(Change.PlayScene(id, level))

    fun speed(speed: Float) = change(Change.Speed(speed))

    fun followDay(on: Boolean) = change(Change.FollowDay(on))

    fun toggleFavourite(colour: Hsv) {
        val now = state.value.favourites
        val same = now.firstOrNull { it.toDp() == colour.toDp() }
        val next = if (same != null) now - same else (listOf(colour) + now).take(8)
        store.favourites = next
        state.update { it.copy(favourites = next) }
    }

    // What only Aura's own bulbs can do

    /** Sends a request the bulb answers by itself. What the app shows changes when that answer arrives. */
    private fun tell(request: JSONObject): Boolean {
        val demo = state.value.demo
        val sent = demo || (link as? AuraLink)?.tell(request) == true
        state.update {
            it.copy(
                light = if (demo) Demo.answer(it.light, request) else it.light,
                problem = if (sent) null else "The bulb isn't connected right now, so nothing was changed.",
            )
        }
        return sent
    }

    fun sleep(minutes: Int, dim: Boolean) { tell(Tell.sleep(minutes, dim)) }

    fun options(change: (Extras) -> Extras) { state.value.light.extras?.let { tell(Tell.options(change(it))) } }

    fun saveAlarm(alarm: Alarm) { if (tell(Tell.alarm(alarm)) && state.value.screen == Screen.ALARM) open(Screen.SCHEDULE) }

    fun deleteAlarm(alarm: Alarm) { if (tell(Tell.noAlarm(alarm.slot))) open(Screen.SCHEDULE) }

    /** Opens [alarm] for changes, or a new one. */
    fun editAlarm(alarm: Alarm? = null) {
        val taken = state.value.light.extras?.alarms.orEmpty().map { it.slot }
        val next = alarm ?: Alarm((0 until ALARMS).firstOrNull { it !in taken } ?: return)
        open(Screen.ALARM)
        editingAlarm(next)
    }

    fun editingAlarm(alarm: Alarm) = state.update { it.copy(alarm = alarm) }

    /** Opens the effect maker with one of the person's own effects, a copy of a built-in one, or something new. */
    fun makeEffect(from: Scene? = null) {
        val slot = from?.ownSlot
        val effect = when {
            from == null -> Scene("", "", listOf(Hsv(265f, 1f, 1f), Hsv(190f, 1f, 1f)), 4_000)
            slot == null && from.id.isNotEmpty() -> from.copy(name = "My ${from.name.lowercase()}")
            else -> from
        }
        open(Screen.MAKER)
        state.update { it.copy(draft = Draft(slot, effect)) }
        preview()
    }

    fun editEffect(change: (Scene) -> Scene) {
        state.update { s -> s.copy(draft = s.draft?.let { it.copy(effect = change(it.effect)) }) }
        preview()
    }

    /** Lets the bulb play the draft. While a slider moves, it gets the newest version a few times a second. */
    private fun preview() {
        if (previewJob?.isActive == true) return
        previewJob = viewModelScope.launch {
            delay(150)
            state.value.draft?.let { tell(Tell.effect(0, it.effect)) }
        }
    }

    fun saveEffect() {
        val draft = state.value.draft ?: return
        val taken = state.value.light.scenes.mapNotNull { it.ownSlot }
        val slot = draft.slot ?: (1..OWN_EFFECTS).firstOrNull { it !in taken }
            ?: return state.update { it.copy(problem = "The bulb has room for $OWN_EFFECTS effects of your own. Delete one first.") }
        previewJob?.cancel()
        if (!tell(Tell.effect(slot, draft.effect))) return
        open(Screen.HOME)
        viewModelScope.launch {
            // Only once the bulb has confirmed it can it be asked to play it.
            val kept = withTimeoutOrNull(4_000) { state.first { s -> s.light.scenes.any { it.ownSlot == slot && it.name == draft.effect.name } } }
            if (kept != null) scene("own$slot") else state.update { it.copy(problem = "The bulb didn't confirm the new effect.") }
        }
    }

    fun deleteEffect() {
        val slot = state.value.draft?.slot ?: return
        if (tell(Tell.noEffect(slot))) open(Screen.HOME)
    }

    /** Takes the strongest colours of a picture into the effect maker. */
    fun coloursFrom(picture: Uri) {
        viewModelScope.launch {
            try {
                val colours = withContext(Dispatchers.IO) { paletteOf(getApplication(), picture) }
                if (state.value.draft == null) makeEffect(Scene("", "From a photo", colours, 5_000)) else editEffect { it.copy(shades = colours) }
            } catch (_: IOException) {
                state.update { it.copy(problem = "That picture couldn't be read.") }
            } catch (_: SecurityException) {
                state.update { it.copy(problem = "Android didn't let Aura open that picture.") }
            }
        }
    }

    /** Where the sound comes from. Tests replace this. */
    internal var microphone: () -> Flow<ShortArray> = Microphone::listen

    private val musicColour = MutableStateFlow<Hsv?>(null)

    /** The colour the music makes right now, many times a second, or null when it is off. */
    val music = musicColour.asStateFlow()

    fun startMusic() {
        val before = musicJob
        fun show(change: (MusicUi) -> MusicUi) = state.update { it.copy(music = change(it.music)) }
        musicJob = viewModelScope.launch(Dispatchers.Default) {
            before?.cancelAndJoin()
            val light = MusicLight(Microphone.RATE)
            show { it.copy(on = true, error = null) }
            try {
                microphone().collect { sound ->
                    light.sensitivity = state.value.music.sensitivity
                    val colour = light.feed(sound, sound.size)
                    musicColour.value = colour
                    (link as? AuraLink)?.live(colour)
                }
            } catch (e: IOException) {
                show { it.copy(error = e.message) }
            } finally {
                musicColour.value = null
                show { it.copy(on = false) }
            }
        }
    }

    fun stopMusic() { musicJob?.cancel() }

    fun sensitivity(value: Float) = state.update { it.copy(music = it.music.copy(sensitivity = value)) }

    fun noMicrophone() = state.update { it.copy(music = it.music.copy(error = "Aura needs the microphone to hear the music. You can allow it in Android's settings for Aura.")) }

    /** One tap from the home screen. */
    fun acceptUpdate() { openSettings(); updateBulb() }

    fun openSettings() {
        open(Screen.SETTINGS)
        setupJob = viewModelScope.launch(Dispatchers.IO) {
            val installed = state.value.light.extras?.version ?: return@launch
            state.update { it.copy(update = UpdateUi(newer = image.version.takeIf { image.newerThan(installed) })) }
        }
    }

    /** Installs the bulb software that comes with this app. If it is cut short, the bulb keeps what it has. */
    fun updateBulb() {
        val bulb = state.value.bulb ?: return
        val before = setupJob
        fun show(next: UpdateUi) = state.update { it.copy(update = next) }
        val offered = state.value.update.newer
        setupJob = viewModelScope.launch(Dispatchers.IO) {
            before?.cancelAndJoin()
            show(UpdateUi(offered, progress = 0f))
            try {
                val setup = manage(bulb)
                val hangUp = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { setup.close() } }
                setup.update(image) { show(UpdateUi(offered, progress = it)) }
                hangUp.cancel()
                val back = withTimeoutOrNull(60_000) { state.first { it.link == Link.ONLINE && it.light.extras?.version == image.version } }
                show(if (back != null) UpdateUi(done = true) else UpdateUi(offered, error = "The bulb hasn't come back with the new version yet. Switch it off and on at the wall."))
            } catch (_: Locked) {
                show(UpdateUi(offered, error = LOCKED))
            } catch (e: IOException) {
                ensureActive()
                show(UpdateUi(offered, error = "The update didn't finish, so the bulb keeps its current version. ${e.message.orEmpty()}".trim()))
            }
        }
    }

    // Google Home and SmartThings, through the person's own relay

    /** Tests replace this. */
    internal var relayBase = "https://" + store.relayHost

    /** The address as people type it, without https. */
    val relayHost get() = relayBase.removePrefix("https://")

    /** Kept in Android's keystore, which the PC that runs the tests doesn't have. */
    internal class Kept(val get: () -> String?, val set: (String?) -> Unit)
    internal var relayToken = Kept({ store.relayToken }, { store.relayToken = it })

    private fun showRelay(change: (RelayUi) -> RelayUi) = state.update { it.copy(relay = change(it.relay)) }

    /** Runs one request to the relay and shows what went wrong, if anything did. */
    private suspend fun withRelay(work: suspend (Relay) -> Unit) {
        try {
            work(Relay(relayBase, relayToken.get()))
        } catch (e: NotJoined) {
            relayToken.set(null)
            showRelay { RelayUi(error = e.message) }
        } catch (_: Locked) {
            showRelay { it.copy(error = LOCKED) }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            showRelay { it.copy(error = if (e is UnknownHostException || e is ConnectException) "The relay can't be reached. Check your internet connection." else e.message ?: "That didn't work.") }
        }
    }

    private fun shown(status: RelayStatus) = showRelay {
        val id = state.value.bulb?.id
        it.copy(joined = true, known = id in status.bulbsOnline, online = status.bulbsOnline[id] == true, services = status.services, error = null)
    }

    /** Opens the page and keeps it up to date while it is shown. */
    fun openVoice() {
        open(Screen.VOICE)
        if (state.value.bulb?.ours != true) return
        setupJob = viewModelScope.launch(Dispatchers.IO) {
            showRelay { RelayUi(joined = relayToken.get() != null) }
            while (true) {
                if (relayToken.get() != null && !state.value.relay.busy) withRelay { shown(it.status()) }
                delay(6_000)
            }
        }
    }

    private fun askRelay(work: suspend (Relay) -> Unit) {
        if (state.value.relay.busy) return
        showRelay { it.copy(busy = true, error = null) }
        viewModelScope.launch(Dispatchers.IO) { try { withRelay(work) } finally { showRelay { it.copy(busy = false) } } }
    }

    fun joinRelay(address: String, code: String) = askRelay {
        val host = hostIn(address)
        val base = if (host == relayHost) relayBase else "https://" + (host ?: throw IOException("That isn't the address of a relay. It looks like aura-relay.example.workers.dev."))
        val token = Relay(base).join(code)
        relayBase = base // Only now is it certain that a relay is there.
        store.relayHost = relayHost
        relayToken.set(token)
        shown(Relay(base, token).status())
    }

    /** Takes an address as it is copied from a browser, or returns null if it can't be one. */
    private fun hostIn(address: String): String? {
        val text = address.trim()
        if (text.isNotEmpty() && text == relayHost) return text
        return text.lowercase().removePrefix("https://").substringBefore('/').takeIf { Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+").matches(it) }
    }

    fun relayCode() = askRelay {
        val (code, seconds) = it.code()
        showRelay { ui -> ui.copy(code = code, codeUntil = System.nanoTime() + seconds * 1_000_000_000L) }
    }

    /** Gives the bulb the relay's address and a key of its own. The way there is the home Wi-Fi, never the internet. */
    fun linkBulb() = askRelay { relay ->
        val bulb = state.value.bulb ?: return@askRelay
        manage(bulb).use { setup ->
            setup.checkUnlocked() // Before the old key is replaced.
            val (host, key) = relay.admit(bulb.id)
            setup.link(host, key)
        }
        for (i in 1..12) {
            delay(1_500)
            val status = relay.status()
            shown(status)
            if (status.bulbsOnline[bulb.id] == true) return@askRelay
        }
        throw IOException("The bulb has the details, but the relay hasn't heard from it yet. Give it a minute.")
    }

    fun unlinkBulb() = askRelay { relay ->
        val bulb = state.value.bulb ?: return@askRelay
        shown(relay.forgetBulb(bulb.id)) // From here on its key is worth nothing, whether or not the bulb hears of it.
        try { manage(bulb).use { it.link(null) } } catch (_: IOException) { }
    }

    fun endService(service: Linked) = askRelay { shown(it.end(service)) }

    // Setup

    fun open(screen: Screen) {
        setupJob?.cancel()
        previewJob?.cancel()
        if (screen != Screen.MUSIC) musicJob?.cancel()
        if (state.value.draft != null) tell(Tell.noEffect(0)) // Back from the draft to the light as it was.
        state.update {
            it.copy(
                screen = screen, keyError = null, findError = null, problem = null, newBulb = NewBulbUi(), wires = WiresUi(),
                draft = null, alarm = null, update = UpdateUi(), music = it.music.copy(error = null),
            )
        }
    }

    fun back() {
        val now = state.value
        open(if (now.screen == Screen.ALARM) Screen.SCHEDULE else if (now.bulb != null || now.demo) Screen.HOME else Screen.FIND)
    }

    /** The port of the bulb's own protocol. Tests replace this. */
    internal var bulbPort = AuraWire.PORT

    fun choose(found: FoundBulb) {
        if (found.ours) {
            if (found.id.isEmpty()) return identify(found)
            save(SavedBulb(found.id, found.ip, found.version))
            return open(Screen.HOME)
        }
        val old = state.value.bulb
        val key = if (old?.id == found.id) old.localKey else null
        save(SavedBulb(found.id, found.ip, found.version, localKey = key))
        open(Screen.KEY)
    }

    private fun identify(found: FoundBulb) {
        viewModelScope.launch {
            try {
                choose(found.copy(id = AuraLink.identify(found.ip)))
            } catch (_: IOException) {
                state.update { it.copy(findError = "No Aura bulb answered at ${found.ip}.") }
            }
        }
    }

    /** Reaches a bulb that is waiting for its Wi-Fi details, over the network it opens itself. Tests replace this. */
    internal var reachNewBulb: suspend CoroutineScope.() -> BulbSetup = {
        val networks = BulbSetup.network(getApplication()).produceIn(this) // Held open until the setup job ends.
        val network = networks.receive() ?: throw IOException("Your phone didn't join the bulb's network.")
        BulbSetup(AuraWire(BulbSetup.ADDRESS, sockets = network.socketFactory, timeout = SETUP_TIMEOUT))
    }

    fun setUpNewBulb() {
        setupJob?.cancel()
        wifiAnswers = Channel()
        fun show(next: NewBulbUi) = state.update { it.copy(newBulb = next) }
        show(NewBulbUi(Step.JOINING))
        setupJob = viewModelScope.launch {
            try {
                val id = giveWifi(::show)
                show(NewBulbUi(Step.FINDING))
                val found = withTimeoutOrNull(60_000) { state.first { s -> s.found.any { it.id == id } }.found.first { it.id == id } }
                    ?: throw IOException("The bulb hasn't appeared on your Wi-Fi. If its password was wrong, the bulb is still waiting, so try again.")
                save(SavedBulb(found.id, found.ip, found.version))
                checkWires()
            } catch (e: IOException) {
                ensureActive()
                show(NewBulbUi(error = e.message ?: "The bulb stopped answering."))
            }
        }
    }

    /** Returns the bulb's id once it has the details of a network it could join. */
    private suspend fun giveWifi(show: (NewBulbUi) -> Unit): String = withBulb(reachNewBulb) { bulb ->
        state.update { s -> s.copy(found = s.found.filter { it.id != bulb.id }) } // Wait for a fresh announcement later.
        show(NewBulbUi(Step.SCANNING))
        val networks = bulb.networks()
        show(NewBulbUi(Step.CHOOSE, networks))
        while (true) {
            val (ssid, password) = wifiAnswers.receive()
            show(NewBulbUi(Step.TRYING, networks))
            // Joining can move the bulb to another channel and cut this connection, which is no failure.
            val joined = try { bulb.join(ssid, password) } catch (_: IOException) { true }
            if (joined) break
            show(NewBulbUi(Step.CHOOSE, networks, "The bulb couldn't join $ssid. Check the password."))
        }
        bulb.id
    }

    /** Keeps a bulb connected while the person reads or types, and hangs up as soon as the job ends. */
    private suspend fun <T> withBulb(reach: suspend CoroutineScope.() -> BulbSetup, block: suspend (BulbSetup) -> T): T =
        withContext(Dispatchers.IO) {
            val bulb = reach()
            if (reach === reachNewBulb) unlock(bulb) // Its first phone becomes its owner.
            launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { bulb.close() } }
            launch { try { while (true) { delay(8_000); bulb.stillHere() } } catch (_: IOException) { } }
            block(bulb).also { coroutineContext.cancelChildren() }
        }

    fun joinWifi(ssid: String, password: String) { wifiAnswers.trySend(ssid to password) }

    /** Lights the bulb's wires one at a time and asks which colour each one is. */
    fun checkWires() {
        val bulb = state.value.bulb ?: return open(Screen.FIND)
        val before = setupJob
        before?.cancel()
        state.update { it.copy(screen = Screen.WIRES, newBulb = NewBulbUi(), wires = WiresUi()) }
        wireAnswers = Channel()
        setupJob = viewModelScope.launch(Dispatchers.IO) {
            before?.join()
            var ui = WiresUi()
            fun show(next: WiresUi) { ui = next; state.update { it.copy(wires = next) } }
            try {
                withBulb({ manage(bulb) }) { setup ->
                    for (wire in 0 until BulbSetup.WIRES) {
                        setup.light(wire)
                        show(ui.copy(wire = wire))
                        val colour = wireAnswers.receive()
                        if (colour != NOTHING) show(ui.copy(known = ui.known + (colour to wire)))
                    }
                    if (ui.known.isEmpty()) throw IOException("Nothing lit up, so the old setting was kept.")
                    setup.saveWires(ui.known)
                }
                open(Screen.HOME)
            } catch (_: Locked) {
                show(WiresUi(error = LOCKED))
            } catch (e: IOException) {
                ensureActive()
                show(WiresUi(error = e.message ?: "The bulb stopped answering."))
            }
        }
    }

    /** [colour] is red, green, blue, white, warm or [NOTHING]. */
    fun wireIs(colour: String) { wireAnswers.trySend(colour) }

    fun demo() {
        linkJob?.cancel()
        store.bulb = null
        state.update { it.copy(screen = Screen.HOME, bulb = null, demo = true, light = Change.Colour(Hsv(234f, 0.87f, 1f)).applyTo(Demo.start(getApplication()))) }
    }

    fun useKey(text: String) {
        val key = text.trim()
        val bulb = state.value.bulb ?: return open(Screen.FIND)
        if (key.toByteArray().size != 16) {
            return state.update { it.copy(keyError = "A local key has exactly 16 characters. This one has ${key.length}.") }
        }
        save(bulb.copy(localKey = key))
        open(Screen.HOME)
    }

    fun fetchKey(region: Region, accessId: String, accessSecret: String) {
        val bulb = state.value.bulb ?: return open(Screen.FIND)
        state.update { it.copy(keyBusy = true, keyError = null) }
        viewModelScope.launch {
            val error = try {
                useKey(TuyaCloud(region, accessId.trim(), accessSecret.trim()).localKey(bulb.id))
                null
            } catch (e: IOException) {
                "Could not get the key: ${e.message ?: "no connection"}"
            } catch (_: JSONException) {
                "Could not get the key: Tuya sent an unexpected answer"
            }
            state.update { it.copy(keyBusy = false, keyError = error ?: it.keyError) }
        }
    }

    private companion object {
        const val SETUP_TIMEOUT = 40_000 // The bulb tries a network for 25 seconds before it answers.
        const val LOCKED = "This phone isn't an owner of the bulb yet. Switch the bulb off and on at the wall once, wait until it reconnects, and try again within five minutes."
    }
}
