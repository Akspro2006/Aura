package app.aura.bulb

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import app.aura.bulb.ui.AddKey
import app.aura.bulb.ui.BulbSettings
import app.aura.bulb.ui.ColourCheck
import app.aura.bulb.ui.EditAlarm
import app.aura.bulb.ui.FeelMovement
import app.aura.bulb.ui.FindBulb
import app.aura.bulb.ui.Home
import app.aura.bulb.ui.Maker
import app.aura.bulb.ui.Music
import app.aura.bulb.ui.NewBulb
import app.aura.bulb.ui.Raised
import app.aura.bulb.ui.Room
import app.aura.bulb.ui.RoomLight
import app.aura.bulb.ui.Schedule
import app.aura.bulb.ui.Voice
import app.aura.bulb.ui.asColour
import app.aura.bulb.ui.glowOf
import app.aura.bulb.ui.liveColour
import app.aura.bulb.ui.sceneColour

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(clear, clear)
        setContent { App(vm) }
    }

    override fun onStart() {
        super.onStart()
        vm.start()
    }

    override fun onStop() {
        vm.stop()
        super.onStop()
    }
}

/** How far a screen is from the home screen. Going deeper slides one way and coming back the other. */
private val Screen.depth get() = when (this) {
    Screen.HOME -> 0
    Screen.NEW_BULB, Screen.WIRES, Screen.ALARM -> 2
    else -> 1
}

@Composable
fun App(vm: MainViewModel) {
    val ui by vm.ui.collectAsState()
    val hasHome = ui.bulb != null || ui.demo
    BackHandler(ui.screen != Screen.HOME && (hasHome || ui.screen != Screen.FIND)) { vm.back() }
    val scroll = rememberScrollState()
    Room(roomLight(ui, vm, scroll)) {
        AnimatedContent(ui.screen, Modifier.fillMaxSize(), label = "screen", transitionSpec = {
            val way = if (targetState.depth >= initialState.depth) SlideDirection.Start else SlideDirection.End
            (fadeIn(tween(260, 70)) + slideIntoContainer(way, spring(0.86f, 340f)) { it / 5 }) togetherWith
                (fadeOut(tween(150)) + slideOutOfContainer(way, spring(1f, 420f)) { it / 7 })
        }) { screen ->
            when (screen) {
                Screen.HOME -> Home(ui, vm, scroll)
                Screen.FIND -> FindBulb(ui, vm)
                Screen.KEY -> AddKey(ui, vm)
                Screen.VOICE -> Voice(ui, vm)
                Screen.NEW_BULB -> NewBulb(ui, vm)
                Screen.WIRES -> ColourCheck(ui, vm)
                Screen.MAKER -> Maker(ui, vm)
                Screen.MUSIC -> Music(ui, vm)
                Screen.SCHEDULE -> Schedule(ui, vm)
                Screen.ALARM -> EditAlarm(ui, vm)
                Screen.SETTINGS -> BulbSettings(ui, vm)
            }
        }
    }
}

/** One lamp for the whole app, showing what the bulb does. It is drawn up on other screens and drops back on the home screen. */
@Composable
private fun roomLight(ui: UiState, vm: MainViewModel, scroll: ScrollState): RoomLight {
    val light = remember { RoomLight() }
    FeelMovement(light.swing)
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding().value
    val home = ui.screen == Screen.HOME
    val away = remember { Animatable(1f) }
    LaunchedEffect(home) { away.animateTo(if (home) 0f else 1f, spring(0.6f, 90f)) }

    val beat = vm.music.collectAsState()
    val draft = ui.draft?.effect?.takeIf { ui.screen == Screen.MAKER }
    val colour = when {
        ui.music.on -> remember { derivedStateOf { beat.value?.copy(v = 1f)?.toRgb()?.asColour() ?: Raised } }
        draft != null -> sceneColour(draft, 0.5f)
        else -> liveColour(ui.light)
    }
    val glow = if (ui.music.on) remember { derivedStateOf { beat.value?.v ?: 0.2f } } else glowOf(ui.light)
    SideEffect {
        light.cord = top + 96
        light.away = away.asState()
        light.scrolled = { scroll.value }
        light.colour = colour
        light.glow = glow
    }
    return light
}
