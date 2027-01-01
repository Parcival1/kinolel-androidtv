package org.jellyfin.androidtv.kinolel

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lebenszyklus für die Live-Verbindung zum Server (Befehle aus der Ferne, Nachrichten, neue Inhalte).
 *
 * Das Jellyfin-SDK (1.8.12) trennt die Verbindung, sobald niemand mehr zuhört, baut sie aber erst wieder auf, wenn
 * mindestens 5 Sekunden niemand zugehört hat (DefaultSocketApi: WhileSubscribed mit stopTimeout). Wer die App kürzer
 * verließ, hatte danach gar keine Verbindung mehr. Darum gilt die App hier nach einer kurzen Pause erst dann wieder als
 * „da“, wenn diese Zeit um ist.
 */
object ServerVerbindung : LifecycleOwner {
	private const val PAUSE_MS = 6_000L

	private val zyklus = LifecycleRegistry(this)
	override val lifecycle: Lifecycle get() = zyklus

	@Volatile
	private var getrennt = -PAUSE_MS
	private var warten: Job? = null

	init {
		val app = ProcessLifecycleOwner.get()
		app.lifecycleScope.launch(Dispatchers.Main.immediate) {
			app.lifecycle.addObserver(LifecycleEventObserver { _, ereignis ->
				when (ereignis) {
					Lifecycle.Event.ON_RESUME -> warten = app.lifecycleScope.launch {
						warte()
						zyklus.currentState = Lifecycle.State.RESUMED
					}

					Lifecycle.Event.ON_PAUSE -> {
						warten?.cancel()
						getrennt = SystemClock.elapsedRealtime()
						if (zyklus.currentState == Lifecycle.State.RESUMED) zyklus.currentState = Lifecycle.State.STARTED
					}

					else -> Unit
				}
			})
		}
	}

	/** Warten, bis das SDK die Verbindung wieder aufbaut (sofort zurück, wenn die App länger weg oder gar nicht weg war). */
	suspend fun warte() {
		val rest = getrennt + PAUSE_MS - SystemClock.elapsedRealtime()
		if (rest > 0) delay(rest)
	}
}
