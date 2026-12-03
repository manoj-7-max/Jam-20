package com.jam20.eyes

import android.content.Intent
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

class BreakActivity : ComponentActivity() {
    private var cycleId by mutableStateOf<String?>(null)
    private var autoAttend by mutableStateOf(false)
    private var resumed by mutableStateOf(false)
    private var completionSent = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        cycleId = intent.getStringExtra(CYCLE_ID)
        autoAttend = intent.getBooleanExtra(AUTO_ATTEND, false)
        setContent {
            JamTheme {
                val runtime by TrackerRuntime.state.collectAsState()
                val cycle = runtime?.cycle?.takeIf { it.id == cycleId }
                val options = runtime?.options
                var elapsed by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
                LaunchedEffect(resumed, cycle?.id, cycle?.attendingUntil, cycle?.pending, autoAttend) {
                    if (!resumed) return@LaunchedEffect
                    if (cycle == null) {
                        if (runtime == null) delay(800)
                        if (TrackerRuntime.state.value?.cycle?.id != cycleId) finish()
                        return@LaunchedEffect
                    }
                    if (cycle.pending && cycle.attendingUntil == 0L && autoAttend) {
                        if (resumed) send(BreakAction.ATTEND)
                    }
                    while (true) {
                        elapsed = SystemClock.elapsedRealtime()
                        if (cycle.attendingUntil > 0 && elapsed >= cycle.attendingUntil) {
                            complete()
                            break
                        }
                        val deadline = cycle.attendingUntil.takeIf { it > 0 }
                        delay(deadline?.let { (it - elapsed).coerceIn(1, 100) } ?: 200)
                    }
                }
                BackHandler { dismiss() }
                val count = when {
                    cycle == null || options == null -> null
                    cycle.attendingUntil > 0 -> displayedSeconds(cycle.attendingUntil - elapsed).coerceAtLeast(1).toString()
                    cycle.pending -> (cycle.restMs / SECOND).toString()
                    else -> {
                        val active = accumulate(cycle.used, cycle.checkpointElapsed, elapsed, cycle.isScreenOn, false)
                        clock(options.workMs - active)
                    }
                }
                Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().padding(24.dp)) {
                    Column(
                        Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("JAM 20", color = Accent, fontSize = 18.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
                        Spacer(Modifier.height(20.dp))
                        Text(
                            count ?: "–", color = Color.White, fontSize = 98.sp,
                            fontWeight = FontWeight.Light, lineHeight = 108.sp,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            if (cycle?.pending == true) "REST YOUR EYES" else "NEXT EYE BREAK",
                            color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(9.dp))
                        if (cycle?.pending == true) {
                            Text("LOOK AT SOMETHING 20 FEET AWAY", color = Muted, textAlign = TextAlign.Center)
                        } else {
                            Text("The timer counts while your screen is on.", color = Muted, textAlign = TextAlign.Center)
                        }
                    }
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (cycle?.pending == true && cycle.attendingUntil == 0L) {
                            Button(onClick = { send(BreakAction.ATTEND) }) { Text("ATTEND BREAK") }
                        }
                        TextButton(onClick = { dismiss() }) {
                            Text(if (cycle?.pending == true) "SKIP BREAK" else "CLOSE")
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        autoAttend = intent.getBooleanExtra(AUTO_ATTEND, false)
        val id = intent.getStringExtra(CYCLE_ID)
        if (cycleId != id) {
            completionSent = false
            cycleId = id
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
    }

    override fun onPause() {
        if (!isChangingConfigurations && currentCycle()?.pending == true && !completionSent) {
            val deadline = currentCycle()?.attendingUntil ?: 0
            if (deadline > 0 && SystemClock.elapsedRealtime() >= deadline &&
                getSystemService(PowerManager::class.java).isInteractive
            ) {
                complete()
            } else {
                dismiss()
            }
        }
        resumed = false
        super.onPause()
    }

    private fun currentCycle() = TrackerRuntime.state.value?.cycle?.takeIf { it.id == cycleId }

    private fun send(action: BreakAction) {
        cycleId?.let { TrackerRuntime.command?.invoke(it, action) }
    }

    private fun complete() {
        if (!completionSent) {
            completionSent = true
            send(BreakAction.COMPLETE)
        }
    }

    private fun dismiss() {
        if (currentCycle()?.pending == true && !completionSent) {
            completionSent = true
            send(BreakAction.SKIP)
        }
        finish()
    }

    companion object {
        const val AUTO_ATTEND = "com.jam20.eyes.AUTO_ATTEND"
        const val CYCLE_ID = "com.jam20.eyes.CYCLE_ID"
    }
}
