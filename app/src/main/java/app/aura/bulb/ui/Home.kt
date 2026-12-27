package app.aura.bulb.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas as GraphicsCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.aura.bulb.MainViewModel
import app.aura.bulb.Screen
import app.aura.bulb.UiState
import app.aura.bulb.tuya.Hsv
import app.aura.bulb.tuya.Link
import app.aura.bulb.tuya.Mode
import app.aura.bulb.tuya.Scene
import kotlin.math.abs
import kotlin.math.roundToInt

private val Moods = listOf(
    "Candle" to Hsv(28f, 0.85f, 0.45f),
    "Sunset" to Hsv(14f, 0.9f, 0.85f),
    "Blossom" to Hsv(330f, 0.55f, 0.9f),
    "Ocean" to Hsv(200f, 0.85f, 0.8f),
    "Forest" to Hsv(130f, 0.7f, 0.6f),
    "Dusk" to Hsv(265f, 0.75f, 0.6f),
    "Night light" to Hsv(24f, 1f, 0.12f),
)

@Composable
fun Home(ui: UiState, vm: MainViewModel, scroll: ScrollState = rememberScrollState()) {
    val light = ui.light
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var tab by remember { mutableIntStateOf(light.mode.ordinal) }
    LaunchedEffect(light.mode) { tab = light.mode.ordinal }

    Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
        Wall(Modifier.widthIn(max = 520.dp).fillMaxSize().verticalScroll(scroll)) { Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().height(statusBar + 330.dp)) {
                // The lamp hangs further back, so it moves more slowly than the controls in front of it.
                LampTouch(light.on, LocalLight.current, vm::power, Modifier.fillMaxSize().graphicsLayer { translationY = scroll.value * 0.3f })
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = statusBar + 12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Txt(light.extras?.name?.ifEmpty { null } ?: if (ui.demo) "Demo bulb" else ui.bulb?.name ?: "No bulb", size = 18, weight = FontWeight.SemiBold)
                        Txt(linkText(ui), size = 14, colour = Soft)
                    }
                    PressText("Setup", { vm.open(Screen.FIND) }, fill = Raised)
                }
            }
            AnimatedContent(
                ui, contentKey = { now -> Triple(now.light.on, now.light.mode, now.light.sceneId.takeIf { now.light.mode == Mode.SCENE }) }, label = "now",
                transitionSpec = { (fadeIn(tween(220)) + scaleIn(spring(0.55f, 500f), 0.86f)) togetherWith fadeOut(tween(110)) using SizeTransform(false) },
            ) { Headline(describe(it), 24) }
            Spacer(Modifier.height(4.dp))
            Txt("Tap or pull the bulb to turn it ${if (light.on) "off" else "on"}", Modifier.padding(horizontal = 20.dp), size = 14, colour = Ink.copy(alpha = 0.92f), align = TextAlign.Center)
            Spacer(Modifier.height(20.dp))

            val side = Modifier.padding(horizontal = 20.dp)
            Column(Modifier.navigationBarsPadding().padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Box(side) { Notice(ui, vm) }
                ui.offer?.let {
                    Column(side.fillMaxWidth().lit(Surface, 20).padding(18.dp)) {
                        Txt("An update for your bulb is ready")
                        Txt("Version $it. It takes about a minute, and the light goes off for a moment.", size = 14, colour = Soft)
                        Spacer(Modifier.height(12.dp))
                        PressText("Update now", vm::acceptUpdate, fill = Accent)
                    }
                }
                ui.problem?.let { Txt(it, side, colour = Problem) }
                light.extras?.let { Box(side) { Shortcuts(it, vm) } }
                Segments(listOf("White", "Colour", "Effects"), tab, { tab = it }, side)
                AnimatedContent(tab, label = "tab", transitionSpec = {
                    val way = if (targetState > initialState) SlideDirection.Start else SlideDirection.End
                    (fadeIn(tween(240, 60)) + slideIntoContainer(way, spring(0.82f, 380f)) { it / 4 }) togetherWith
                        (fadeOut(tween(120)) + slideOutOfContainer(way, spring(1f, 500f)) { it / 5 }) using SizeTransform(false) { _, _ -> spring(0.9f, 400f) }
                }) { shown ->
                    // Its own wall, so its shadows come and go with it. It has room at the sides and below for them.
                    Wall(Modifier.fillMaxWidth()) { Column(side.padding(bottom = 12.dp), Arrangement.spacedBy(20.dp)) {
                        when (shown) {
                            Mode.WHITE.ordinal -> WhitePanel(ui, vm)
                            Mode.COLOUR.ordinal -> ColourPanel(ui, vm)
                            else -> ScenePanel(ui, vm)
                        }
                    } }
                }
                MoreCard("Google Home and SmartThings", "Control the bulb by voice and from other apps", side.fillMaxWidth(), vm::openVoice)
            }
        } }
    }
}

private fun linkText(ui: UiState) = when {
    ui.demo -> "Nothing is connected"
    ui.link == Link.CONNECTING -> "Connecting"
    ui.link == Link.OFFLINE -> "Not reachable"
    ui.link == Link.KEY_NEEDED -> "Connected, view only"
    ui.link == Link.KEY_REJECTED -> "Connected, wrong key"
    else -> "Connected on Wi-Fi"
}

private fun describe(ui: UiState): String = ui.light.run {
    if (!on) return "Off"
    when (mode) {
        Mode.WHITE -> "White at ${(brightness * 100).roundToInt()}%"
        Mode.COLOUR -> "${nameOf(colour)} at ${(colour.v * 100).roundToInt()}%"
        Mode.SCENE -> scenes.firstOrNull { it.id == sceneId }?.name ?: "Effect"
    }
}

internal fun nameOf(c: Hsv): String {
    if (c.s < 0.12f) return "Soft white"
    val hue = when (c.h.roundToInt() % 360) {
        in 0..14, in 346..359 -> "red"
        in 15..42 -> "orange"
        in 43..68 -> "yellow"
        in 69..160 -> "green"
        in 161..195 -> "cyan"
        in 196..250 -> "blue"
        in 251..288 -> "purple"
        else -> "pink"
    }
    return if (c.s < 0.5f) "Pale $hue" else hue.replaceFirstChar { it.uppercase() }
}

@Composable
private fun Notice(ui: UiState, vm: MainViewModel) {
    val (text, action, target) = when {
        ui.demo -> Triple("This is a demo, so your real bulb won't change.", "Connect my bulb", Screen.FIND)
        ui.link == Link.KEY_NEEDED -> Triple("You can see what the bulb is doing. To control it, add its key.", "Add key", Screen.KEY)
        ui.link == Link.KEY_REJECTED -> Triple("The bulb ignored that command. Its key has probably changed.", "Update key", Screen.KEY)
        ui.link == Link.OFFLINE -> Triple("Can't reach the bulb. Check that it has power and that your phone is on the same Wi-Fi.", "Find it again", Screen.FIND)
        else -> Triple("", "", Screen.HOME)
    }
    AnimatedVisibility(text.isNotEmpty()) {
        Column(Modifier.fillMaxWidth().lit(Surface, 20).padding(18.dp)) {
            Txt(text)
            Spacer(Modifier.height(12.dp))
            PressText(action, { vm.open(target) }, fill = Ink)
        }
    }
}

@Composable
private fun WhitePanel(ui: UiState, vm: MainViewModel) {
    LightBar("Brightness", ui.light.brightness, { vm.white(it) }, Brush.horizontalGradient(listOf(Color(0xFF6B6250), Color(0xFFFFF1DA))))
    val extras = ui.light.extras
    if (extras != null) Card {
        Toggle("Follow the time of day", extras.followsDay, vm::followDay)
        Txt("Cool white at noon, and warmer towards the evening.", size = 14, colour = Soft)
    }
    if (extras?.followsDay != true) ui.light.warmth?.let { warmth ->
        LightBar(
            "Warmth", warmth, { vm.white(ui.light.brightness, it) },
            Brush.horizontalGradient(listOf(Color(0xFFDCE9FF), Color(0xFFFFF1DA), Color(0xFFFFB866))), filled = false,
        )
    }
}

@Composable
private fun ColourPanel(ui: UiState, vm: MainViewModel) {
    val now = ui.light.colour
    ColourPad(now, "Colour picker, now ${nameOf(now)}. Moods and favourites below set colours without dragging.") { h, s -> vm.colour(Hsv(h, s, now.v)) }
    val full = now.copy(v = 1f).toRgb().asColour()
    LightBar("Brightness", now.v, { vm.colour(now.copy(v = it)) }, Brush.horizontalGradient(listOf(lerp(full, Room, 0.65f), full)))

    Column {
        Txt("Moods", colour = Soft)
        Spacer(Modifier.height(8.dp))
        SideRow {
            for ((name, mood) in Moods) Press({ vm.colour(mood) }, fill = Surface, corner = 18) {
                Row(Modifier.padding(horizontal = 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Dot(mood.copy(v = mood.v.coerceAtLeast(0.4f)), 22)
                    Txt(name)
                }
            }
        }
    }
    Column {
        val saved = ui.favourites.any { it.toDp() == now.toDp() }
        Txt("Favourites", colour = Soft)
        Spacer(Modifier.height(8.dp))
        SideRow {
            PressText(if (saved) "Remove this colour" else "Save this colour", { vm.toggleFavourite(now) }, fill = Surface)
            for (f in ui.favourites) Press(
                { vm.colour(f) }, Modifier.semantics { contentDescription = "${nameOf(f)} at ${(f.v * 100).roundToInt()}%" }, fill = Surface, corner = 18,
            ) { Dot(f, 30) }
        }
    }
}

@Composable
internal fun Dot(colour: Hsv, size: Int) = Box(Modifier.size(size.dp).clip(RoundedCornerShape(50)).background(colour.toRgb().asColour()))

/** Left to right picks the hue, top to bottom goes from vivid to pale. */
@Composable
internal fun ColourPad(colour: Hsv, description: String, onPick: (Float, Float) -> Unit) {
    val pick by rememberUpdatedState(onPick)
    var held by remember { mutableStateOf(false) }
    val grab by animateFloatAsState(if (held) 1f else 0f, spring(0.45f, 500f), label = "grab")
    // Under the finger the ring follows at once. When a mood or the bulb changes the colour, it glides there.
    val ring = remember { Animatable(Offset(colour.h, colour.s), Offset.VectorConverter) }
    LaunchedEffect(colour.h, colour.s, held) { Offset(colour.h, colour.s).let { if (held) ring.snapTo(it) else ring.animateTo(it, spring(0.75f, 260f)) } }
    Spacer(
        Modifier.fillMaxWidth().height(190.dp).lit(Surface, 24)
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                awaitEachGesture {
                    fun at(p: Offset) = pick((p.x / size.width).coerceIn(0f, 1f) * 359f, 1f - (p.y / size.height).coerceIn(0f, 1f))
                    val down = awaitFirstDown()
                    var last = down.position
                    // A quick swipe up or down is meant for the page. Resting a moment, tapping or going sideways picks a colour.
                    val swipe = withTimeoutOrNull(110) {
                        while (true) {
                            val touch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            if (touch == null || !touch.pressed) break
                            last = touch.position
                            val way = last - down.position
                            if (way.getDistance() > viewConfiguration.touchSlop) {
                                if (abs(way.y) > 1.5f * abs(way.x)) return@withTimeoutOrNull true
                                touch.consume()
                                break
                            }
                        }
                        false
                    }
                    if (swipe == true) return@awaitEachGesture
                    held = true
                    at(last)
                    try { drag(down.id) { it.consume(); at(it.position) } } finally { held = false }
                }
            }
            .drawWithCache {
                // Painted once: the lamp above redraws every frame, and this never changes.
                val spectrum = ImageBitmap(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
                CanvasDrawScope().draw(this, layoutDirection, GraphicsCanvas(spectrum), size) {
                    drawRect(Brush.horizontalGradient((0..6).map { Hsv(it * 60f, 1f, 1f).toRgb().asColour() }))
                    drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0f), Color.White)))
                }
                onDrawBehind { drawImage(spectrum) }
            }
            .drawBehind {
                val r = (15 + 9 * grab).dp.toPx()
                val edge = r + 5.dp.toPx()
                val spot = Offset(
                    (ring.value.x / 359f * size.width).coerceIn(edge, size.width - edge),
                    ((1f - ring.value.y) * size.height).coerceIn(edge, size.height - edge),
                )
                for (i in 1..4) drawCircle(Color.Black.copy(alpha = 0.10f), r + (2 + 2 * i).dp.toPx(), spot + Offset(0f, 3.dp.toPx()))
                drawCircle(colour.copy(v = 1f).toRgb().asColour(), r, spot)
                drawCircle(Color.White, r, spot, style = Stroke(3.dp.toPx()))
            }
    )
}

private val Groups = listOf("own" to "Yours", "calm" to "Calm", "lively" to "Lively", "festive" to "Festive", "" to "")

@Composable
private fun ScenePanel(ui: UiState, vm: MainViewModel) {
    val light = ui.light
    if (light.scenes.isEmpty()) return Txt("The bulb hasn't reported any effects yet.", colour = Soft)
    val playing = light.scenes.firstOrNull { it.id == light.sceneId && light.mode == Mode.SCENE }
    light.extras?.let { extras ->
        if (playing != null) {
            LightBar("Brightness", light.brightness, { vm.scene(playing.id, it) }, Brush.horizontalGradient(listOf(Color(0xFF6B6250), Color(0xFFFFF1DA))))
            LightBar("Speed", extras.speed, vm::speed, Brush.horizontalGradient(listOf(Raised, Accent)))
            PressText(if (playing.ownSlot != null) "Change ${playing.name}" else "Make my own version of ${playing.name}", { vm.makeEffect(playing) }, Modifier.fillMaxWidth(), fill = Surface)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PressText("New effect", { vm.makeEffect() }, Modifier.weight(1f), fill = Surface)
            PressText("From a photo", rememberPhotoColours(vm), Modifier.weight(1f), fill = Surface)
        }
    }
    Txt("Effects run inside the bulb and keep going without the phone.", size = 14, colour = Soft)
    for ((group, title) in Groups) {
        val scenes = light.scenes.filter { it.group == group }.ifEmpty { null } ?: continue
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title.isNotEmpty()) Txt(title, colour = Soft)
            for (pair in scenes.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (scene in pair) SceneTile(scene, scene == playing, light.extras?.speed ?: 0.5f, Modifier.weight(1f)) { vm.scene(scene.id) }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** Shows an effect's colours. Only the one that is playing moves, so a long list stays light on the battery. */
@Composable
private fun SceneTile(scene: Scene, chosen: Boolean, speed: Float, modifier: Modifier, onClick: () -> Unit) {
    val live = if (chosen) sceneColour(scene, speed) else null
    val still = remember(scene) { scene.shades.map { it.copy(v = it.v.coerceAtLeast(0.3f)).toRgb().asColour() }.let { if (it.size == 1) it + lerp(it[0], Room, 0.5f) else it } }
    val edge by animateColorAsState(if (chosen) Ink else Ink.copy(alpha = 0f), label = "edge")
    Press(
        onClick, modifier.border(2.dp, edge, RoundedCornerShape(20.dp)).semantics { selected = chosen },
        fill = Surface, corner = 20, halo = live?.let { { it.value } },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Spacer(Modifier.fillMaxWidth().height(40.dp).drawBehind { if (live != null) drawRect(live.value) else drawRect(Brush.horizontalGradient(still)) })
            Txt(scene.name, Modifier.padding(horizontal = 14.dp, vertical = 11.dp), weight = FontWeight.Medium)
        }
    }
}
