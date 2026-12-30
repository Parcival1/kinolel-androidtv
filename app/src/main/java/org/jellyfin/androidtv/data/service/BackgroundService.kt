package org.jellyfin.androidtv.data.service

import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.auth.model.Server
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.constant.BackdropBehavior
import org.jellyfin.androidtv.util.apiclient.getUrl
import org.jellyfin.androidtv.util.apiclient.itemBackdropImages
import org.jellyfin.androidtv.util.apiclient.parentBackdropImages
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.imageApi
import org.jellyfin.sdk.model.api.BaseItemDto
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class BackgroundService(
	private val context: Context,
	private val jellyfin: Jellyfin,
	private val api: ApiClient,
	private val userPreferences: UserPreferences,
	private val imageLoader: ImageLoader,
) {
	companion object {
		val SLIDESHOW_DURATION = 30.seconds
		val TRANSITION_DURATION = 800.milliseconds

		// KinoLel (Lel 30.12.2026: Startseite friert beim Stöbern kurz ein): Hintergrund erst laden, wenn der Fokus kurz ruht,
		// und in 720p statt im Original (oft 4K = 33 MB Speicher je Bild; er ist abgedunkelt/weichgezeichnet, man sieht keinen Unterschied)
		private val RUHE = 350.milliseconds
		private const val BREITE = 1280
		private const val HOEHE = 720
	}

	// Async
	private val scope = MainScope()
	private var loadBackgroundsJob: Job? = null
	private var updateBackgroundTimerJob: Job? = null
	private var lastBackgroundTimerUpdate = 0L

	// Current background data
	private var _backgrounds = emptyList<String>()
	private var _backgroundCleared = true
	private var _currentIndex = 0
	private var _currentBackground = MutableStateFlow<ImageBitmap?>(null)
	private var _blurBackground = MutableStateFlow(false)
	private var _enabled = MutableStateFlow(true)
	val currentBackground get() = _currentBackground.asStateFlow()
	val blurBackground get() = _blurBackground.asStateFlow()
	val enabled get() = _enabled.asStateFlow()

	/**
	 * Use all available backdrops from [baseItem] as background.
	 */
	fun setBackground(baseItem: BaseItemDto?) {
		val backdropBehavior = userPreferences[UserPreferences.backdropBehavior]

		// Check if item is set and backgrounds are enabled
		if (baseItem == null || backdropBehavior == BackdropBehavior.DISABLED)
			return clearBackgrounds()

		// Enable blur for backdrops
		_blurBackground.value = backdropBehavior == BackdropBehavior.BACKDROP_WITH_BLUR

		// Get all backdrop urls
		val backdropUrls = (baseItem.itemBackdropImages + baseItem.parentBackdropImages)
			.map { it.getUrl(api, fillWidth = BREITE, fillHeight = HOEHE) }
			.toSet()

		loadBackgrounds(backdropUrls)
	}

	/**
	 * Use splashscreen from [server] as background.
	 */
	fun setBackground(server: Server) {
		// KinoLel (Lel 24.10.): nicht das Startbild aus dem Server-Branding (altes KinoLel-Design) zeigen,
		// sondern den KinoLel-Hintergrund der App (Theme, Verlauf wie auf kinolel.de)
		if (true) return clearBackgrounds()

		// Check if item is set and backgrounds are enabled
		if (userPreferences[UserPreferences.backdropBehavior] == BackdropBehavior.DISABLED)
			return clearBackgrounds()

		// Check if splashscreen is enabled in (cached) branding options
		if (!server.splashscreenEnabled)
			return clearBackgrounds()

		// Disable blur on splashscreen
		_blurBackground.value = false

		// Manually grab the backdrop URL
		val api = jellyfin.createApi(baseUrl = server.address)
		val splashscreenUrl = api.imageApi.getSplashscreenUrl()

		loadBackgrounds(setOf(splashscreenUrl))
	}

	private fun loadBackgrounds(backdropUrls: Set<String>) {
		if (backdropUrls.isEmpty()) return clearBackgrounds()

		// Re-enable backgrounds if disabled
		_enabled.value = true

		// KinoLel: gleicher Hintergrund (z. B. Folgen derselben Serie) -> nichts neu laden
		val urls = backdropUrls.toList()
		if (!_backgroundCleared && urls == _backgrounds) return

		// Cancel current loading job
		loadBackgroundsJob?.cancel()
		updateBackgroundTimerJob?.cancel()
		_backgrounds = urls
		_backgroundCleared = false
		_currentIndex = 0

		loadBackgroundsJob = scope.launch {
			delay(RUHE)
			update()
		}
	}

	/** KinoLel: nur das gerade gezeigte Bild laden, weitere erst, wenn sie an der Reihe sind (Diashow alle 30 s) */
	private suspend fun load(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
		imageLoader.execute(
			request = ImageRequest.Builder(context)
				.data(url)
				.size(BREITE, HOEHE)
				.build()
		).image?.toBitmap()?.apply { prepareToDraw() }?.asImageBitmap()
	}

	fun clearBackgrounds() {
		loadBackgroundsJob?.cancel()
		updateBackgroundTimerJob?.cancel()

		// Re-enable backgrounds if disabled
		_enabled.value = true

		_backgrounds = emptyList()
		_backgroundCleared = true
		_currentBackground.value = null
	}

	/**
	 * Disable the showing of backgrounds until any function manipulating the backgrounds is called.
	 */
	fun disable() {
		_enabled.value = false
	}

	private suspend fun update() {
		// Get next background to show
		if (_currentIndex >= _backgrounds.size) _currentIndex = 0
		val background = _backgrounds.getOrNull(_currentIndex)?.let { url -> load(url) }

		// Let a running transition finish first
		val rest = lastBackgroundTimerUpdate + TRANSITION_DURATION.inWholeMilliseconds - Instant.now().toEpochMilli()
		if (rest > 0) delay(rest.milliseconds)
		lastBackgroundTimerUpdate = Instant.now().toEpochMilli()

		// Set background
		_currentBackground.value = background

		// Set timer for next background
		if (_backgrounds.size > 1) setTimer()
	}

	private fun setTimer() {
		updateBackgroundTimerJob?.cancel()
		updateBackgroundTimerJob = scope.launch {
			delay(SLIDESHOW_DURATION)
			_currentIndex++
			update()
		}
	}
}
