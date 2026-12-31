package org.jellyfin.androidtv.ui.browsing

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.activity.addCallback
import org.jellyfin.androidtv.kinolel.Aktualisierung
import org.jellyfin.androidtv.kinolel.KinoLelMeldungenAnzeige
import org.jellyfin.androidtv.kinolel.Neuigkeiten
import org.jellyfin.androidtv.kinolel.PinEingabe
import org.jellyfin.androidtv.kinolel.PinEingabeAnzeige
import org.jellyfin.androidtv.kinolel.ProfilSperre
import org.jellyfin.androidtv.ui.playback.MediaManager
import org.jellyfin.androidtv.kinolel.Sprache
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.integration.LeanbackChannelWorker
import org.jellyfin.androidtv.ui.InteractionTrackerViewModel
import org.jellyfin.androidtv.ui.background.AppBackground
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.ProvideLocalInteractionTracker
import org.jellyfin.androidtv.ui.composable.compat.AppNavigationHost
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.screensaver.InAppScreensaver
import org.jellyfin.androidtv.ui.settings.compat.MainActivitySettings
import org.jellyfin.androidtv.ui.startup.StartupActivity
import org.jellyfin.androidtv.util.applyTheme
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class MainActivity : FragmentActivity() {
	private val navigationRepository by inject<NavigationRepository>()
	private val sessionRepository by inject<SessionRepository>()
	private val userRepository by inject<UserRepository>()
	private val interactionTrackerViewModel by viewModel<InteractionTrackerViewModel>()
	private val workManager by inject<WorkManager>()
	private val kinolelApi by inject<ApiClient>()
	private val profilSperre by inject<ProfilSperre>()
	private val mediaManager by inject<MediaManager>()

	// KinoLel: gewählte Sprache auch vor Android 13
	override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Sprache.fuerActivity(newBase))

	override fun onCreate(savedInstanceState: Bundle?) {
		applyTheme()

		super.onCreate(savedInstanceState)

		if (!validateAuthentication()) return

		interactionTrackerViewModel.keepScreenOn.flowWithLifecycle(lifecycle, Lifecycle.State.RESUMED)
			.onEach { keepScreenOn ->
				if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
				else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
			}.launchIn(lifecycleScope)

		if (savedInstanceState == null && navigationRepository.canGoBack) navigationRepository.reset(clearHistory = true)

		// KinoLel: Zurück auf der Startseite (nichts mehr zurück) -> Google-TV-Startbildschirm, KinoLel bleibt im Hintergrund
		// und ist beim nächsten Öffnen sofort da (kein „App beenden?“, ein Druck weniger). Seiten und Player haben eigene
		// Zurück-Behandlung und kommen vorher dran.
		onBackPressedDispatcher.addCallback(this) { moveTaskToBack(true) }

		navigationRepository.currentAction
			.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED)
			.onEach {
				interactionTrackerViewModel.notifyInteraction(canCancel = false, userInitiated = false)
			}.launchIn(lifecycleScope)

		setContent {
			JellyfinTheme {
				ProvideLocalInteractionTracker(
					interactionTracker = { interactionTrackerViewModel.notifyInteraction(false, userInitiated = true) }
				) {
					AppBackground()
					AppNavigationHost(
						navigationRepository = navigationRepository,
					)
					InAppScreensaver()
					MainActivitySettings()
					// KinoLel: Dialoge (Update, Was ist neu, Nachrichten vom Server) im KinoLel-Stil
					KinoLelMeldungenAnzeige()
					PinEingabeAnzeige()
				}
			}
		}
	}

	override fun onStart() {
		// KinoLel: nach längerer Pause Profil mit PIN wieder verschließen (vor dem Aufwecken der Seiten)
		if (profilSperre.zurueckNachPause(mediaManager.isPlayingAudio)) {
			val session = sessionRepository.currentSession.value
			if (session != null && profilSperre.hatPin(session.serverId, session.userId)) {
				Timber.i("KinoLel-PIN: Pause zu lang, Profil gesperrt")
				PinEingabe.alleSchliessen()
				profilSperre.sofortFragen = true
				sessionRepository.destroyCurrentSession()
			}
		}

		super.onStart()
	}

	override fun onResume() {
		super.onResume()

		if (!validateAuthentication()) return

		applyTheme()

		interactionTrackerViewModel.activityPaused = false

		// KinoLel: Sprache des Kontos (Deutsch/Magyar wie auf kinolel.de gewählt) zuerst, dann einmalig „Was ist neu“ nach
		// einem Update und die Suche nach einer neuen Version – beides in dieser Sprache (Lel 25.10.). Stellt sie die
		// App-Sprache um, baut Android die Activity neu auf; die Meldungen kommen dann beim nächsten onResume.
		lifecycleScope.launch {
			if (Sprache.ausKonto(this@MainActivity, kinolelApi) || !isActive) return@launch
			Neuigkeiten.zeigenFallsNeu(this@MainActivity)
			Aktualisierung.pruefen(this@MainActivity)
		}
	}

	private fun validateAuthentication(): Boolean {
		if (sessionRepository.currentSession.value == null || userRepository.currentUser.value == null) {
			Timber.w("Activity ${this::class.qualifiedName} started without a session, bouncing to StartupActivity")
			startActivity(Intent(this, StartupActivity::class.java))
			finish()
			return false
		}

		return true
	}

	override fun onPause() {
		super.onPause()

		interactionTrackerViewModel.activityPaused = true
	}

	override fun onStop() {
		super.onStop()
		if (!isChangingConfigurations && !isFinishing) profilSperre.verlassen()

		workManager.enqueue(OneTimeWorkRequestBuilder<LeanbackChannelWorker>().build())

		lifecycleScope.launch(Dispatchers.IO) {
			Timber.i("MainActivity stopped")
			sessionRepository.restoreSession(destroyOnly = true)
		}
	}

	// Forward key events to fragments

	private fun Fragment.onKeyEvent(keyCode: Int, event: KeyEvent?): Boolean {
		var result = childFragmentManager.fragments.any { it.onKeyEvent(keyCode, event) }
		if (!result && this is View.OnKeyListener) result = onKey(currentFocus, keyCode, event)
		return result
	}

	private fun onKeyEvent(keyCode: Int, event: KeyEvent?): Boolean = supportFragmentManager.fragments
		.any { it.onKeyEvent(keyCode, event) }

	override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean =
		onKeyEvent(keyCode, event) || super.onKeyDown(keyCode, event)

	override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean =
		onKeyEvent(keyCode, event) || super.onKeyUp(keyCode, event)

	override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean =
		onKeyEvent(keyCode, event) || super.onKeyUp(keyCode, event)
}
