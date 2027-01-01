package org.jellyfin.androidtv.kinolel

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.constant.ClockBehavior
import org.jellyfin.androidtv.ui.ScreensaverLock
import org.jellyfin.androidtv.ui.base.CircularProgressIndicator
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.MediaManager
import org.jellyfin.androidtv.ui.shared.toolbar.ToolbarClock
import org.jellyfin.androidtv.util.Utils
import org.jellyfin.androidtv.util.profile.createDeviceProfile
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.hlsSegmentApi
import org.jellyfin.sdk.api.client.extensions.mediaInfoApi
import org.jellyfin.sdk.api.client.extensions.playStateApi
import org.jellyfin.sdk.model.ServerVersion
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.DeviceProfile
import org.jellyfin.sdk.model.api.DlnaProfileType
import org.jellyfin.sdk.model.api.MediaSourceInfo
import org.jellyfin.sdk.model.api.MediaStreamProtocol
import org.jellyfin.sdk.model.api.PlayMethod
import org.jellyfin.sdk.model.api.PlaybackErrorCode
import org.jellyfin.sdk.model.api.PlaybackInfoDto
import org.jellyfin.sdk.model.api.PlaybackOrder
import org.jellyfin.sdk.model.api.PlaybackProgressInfo
import org.jellyfin.sdk.model.api.PlaybackStartInfo
import org.jellyfin.sdk.model.api.PlaybackStopInfo
import org.jellyfin.sdk.model.api.PlaystateCommand
import org.jellyfin.sdk.model.api.RepeatMode
import org.jellyfin.sdk.model.api.TranscodingProfile
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import org.koin.android.ext.android.inject
import timber.log.Timber
import java.util.UUID

/**
 * Live-Player wie in der Samsung-App: hoch/runter wechselt den Sender, jede andere Taste zeigt die Leiste, Zurück blendet
 * erst die Leiste aus und beendet dann. Der Server reicht den Stream nur durch (HLS, H.264 + AAC) und muss beim Beenden
 * Bescheid bekommen. Im Hintergrund läuft nichts weiter; beim Zurückkommen geht es live weiter.
 */
@OptIn(UnstableApi::class)
class LiveSpielerFragment : Fragment() {
	companion object {
		const val ARG_SENDER = "sender"
		private const val BITRATE = 30_000_000
		private const val VERSUCHE = 3
		private const val PAUSE_JE_VERSUCH_MS = 1_500L
		private const val FRIST_MS = 45_000L
		private const val MELDETAKT_MS = 10_000L
		private const val PUFFER_ANZEIGE_MS = 600L
		private const val LEISTE_MS = 6_000L

		/** Überlebt den Player: Schließen und Abmelden beim Server laufen danach noch zu Ende. */
		private val hintergrund = CoroutineScope(SupervisorJob() + Dispatchers.Main)
	}

	/** Ein beim Server geöffneter Senderstream */
	private class Strom(val sender: UUID, val quelle: MediaSourceInfo, val sitzung: String?) {
		var gemeldet = false
	}

	private val api by inject<ApiClient>()
	private val httpFactory by inject<HttpDataSource.Factory>()
	private val userPreferences by inject<UserPreferences>()
	private val serverVersion by inject<ServerVersion>()
	private val mediaManager by inject<MediaManager>()
	private val navigationRepository by inject<NavigationRepository>()

	private var alle: List<BaseItemDto> = emptyList()
	private var sender by mutableStateOf<BaseItemDto?>(null)
	private var player by mutableStateOf<ExoPlayer?>(null)
	private var laedt by mutableStateOf(true)
	private var steht by mutableStateOf(false)
	private var leiste by mutableStateOf(true)
	private var leisteNr by mutableIntStateOf(0)

	private var strom: Strom? = null
	private var versuch = 0
	private var lauf: Job? = null
	private var puffer: Job? = null

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		LiveTv.zuletzt = arguments?.getString(ARG_SENDER)?.toUUIDOrNull()
	}

	override fun onStart() {
		super.onStart()
		mediaManager.clearAudioQueue()
		LiveTv.fernsteuerung = ::befehl
		versuch = 0
		starte()
	}

	override fun onStop() {
		LiveTv.fernsteuerung = null
		lauf?.cancel()
		schliesse()
		super.onStop()
	}

	private fun befehl(was: PlaystateCommand) {
		when (was) {
			PlaystateCommand.STOP -> beende()
			PlaystateCommand.NEXT_TRACK -> schalte(1)
			PlaystateCommand.PREVIOUS_TRACK -> schalte(-1)
			PlaystateCommand.PAUSE -> player?.pause()
			PlaystateCommand.UNPAUSE -> player?.play()
			PlaystateCommand.PLAY_PAUSE -> spielPause()
			else -> Unit
		}
	}

	private fun spielPause() {
		player?.let { if (it.playWhenReady) it.pause() else it.play() }
	}

	private fun beende() {
		if (isAdded && !isStateSaved) navigationRepository.goBack()
	}

	private fun zeige() {
		leiste = true
		leisteNr++
	}

	private fun schalte(richtung: Int) {
		if (alle.isEmpty()) return
		val stelle = alle.indexOfFirst { it.id == LiveTv.zuletzt }.coerceAtLeast(0)
		alle[(stelle + richtung + alle.size) % alle.size].let {
			LiveTv.zuletzt = it.id
			sender = it
		}
		versuch = 0
		starte()
	}

	private fun starte() {
		lauf?.cancel()
		schliesse()
		laedt = true
		zeige()
		lauf = lifecycleScope.launch {
			try {
				if (alle.isEmpty()) alle = LiveTv.sender(api)
				val ziel = alle.firstOrNull { it.id == LiveTv.zuletzt } ?: error("Sender nicht gefunden")
				sender = ziel
				val offen = oeffne(ziel.id)
				strom = offen
				spiele(api.createUrl(requireNotNull(offen.quelle.transcodingUrl), ignorePathParameters = true))
				melde(offen)
			} catch (e: CancellationException) {
				throw e
			} catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
				Timber.w(e, "KinoLel: Live ${sender?.name}")
				if (e is Abgelehnt) abbruch(e.meldung) else nochmal()
			}
		}
	}

	private class Abgelehnt(val meldung: Int) : Exception("Server lehnt ab")

	private suspend fun oeffne(id: UUID): Strom {
		val grund = createDeviceProfile(requireContext(), userPreferences, serverVersion)
		val profil = grund.copy(
			directPlayProfiles = emptyList(),
			transcodingProfiles = listOf(
				TranscodingProfile(
					container = "ts",
					type = DlnaProfileType.VIDEO,
					videoCodec = "h264",
					audioCodec = "aac",
					protocol = MediaStreamProtocol.HLS,
					minSegments = 3, // erst antworten, wenn etwas Vorrat da ist
					conditions = emptyList(),
				)
			),
		)
		// Nicht abbrechbar: Was der Server geöffnet hat, muss auch wieder geschlossen werden
		val anfrage = hintergrund.async { fordereAn(id, profil) }
		return try {
			anfrage.await()
		} catch (e: CancellationException) {
			hintergrund.launch { runCatching { anfrage.await() }.onSuccess(::raeumeAuf) }
			throw e
		}
	}

	private suspend fun fordereAn(id: UUID, profil: DeviceProfile): Strom {
		val antwort = withContext(Dispatchers.IO) {
			api.mediaInfoApi.getPostedPlaybackInfo(
				itemId = id,
				data = PlaybackInfoDto(
					deviceProfile = profil,
					maxStreamingBitrate = minOf(BITRATE, profil.maxStreamingBitrate ?: BITRATE),
					autoOpenLiveStream = true,
					enableDirectPlay = false,
					enableDirectStream = true,
					enableTranscoding = true,
					allowVideoStreamCopy = true,
					allowAudioStreamCopy = true,
				),
			).content
		}
		when (antwort.errorCode) {
			null -> Unit
			PlaybackErrorCode.RATE_LIMIT_EXCEEDED -> throw Abgelehnt(R.string.msg_playback_restricted)
			PlaybackErrorCode.NOT_ALLOWED -> throw Abgelehnt(R.string.msg_playback_not_allowed)
			else -> throw Abgelehnt(R.string.msg_playback_incompatible)
		}
		return Strom(id, antwort.mediaSources.first(), antwort.playSessionId)
	}

	private fun spiele(adresse: String) {
		val context = requireContext()
		val neu = ExoPlayer.Builder(context)
			.setRenderersFactory(DefaultRenderersFactory(context).setEnableDecoderFallback(true))
			.setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, httpFactory)))
			.setAudioAttributes(
				AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
				true,
			)
			.build()
		player = neu
		neu.addListener(object : Player.Listener {
			override fun onIsPlayingChanged(isPlaying: Boolean) {
				if (player !== neu || !isPlaying) return
				puffer?.cancel()
				laedt = false
				if (!steht) {
					steht = true
					zeige()
				}
			}

			override fun onPlaybackStateChanged(playbackState: Int) {
				if (player !== neu) return
				if (playbackState == Player.STATE_ENDED) nochmal()
				if (playbackState == Player.STATE_BUFFERING && steht) {
					puffer?.cancel()
					puffer = lifecycleScope.launch {
						delay(PUFFER_ANZEIGE_MS)
						laedt = true
					}
				}
			}

			override fun onPlayerError(error: PlaybackException) {
				if (player !== neu) return
				Timber.w(error, "KinoLel: Live ${sender?.name}")
				if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
					neu.seekToDefaultPosition()
					neu.prepare()
				} else nochmal()
			}
		})
		neu.setMediaItem(MediaItem.Builder().setUri(adresse).setMimeType(MimeTypes.APPLICATION_M3U8).build())
		neu.playWhenReady = true
		neu.prepare()
	}

	/** Wartet auf das Bild und meldet dem Server dann Start und Fortschritt, bis der Sender wechselt oder der Player zugeht. */
	private suspend fun melde(offen: Strom) {
		withTimeoutOrNull(FRIST_MS) { snapshotFlow { steht }.first { it } } ?: error("Zeit abgelaufen")
		offen.gemeldet = true
		senden("Start") {
			api.playStateApi.reportPlaybackStart(
				PlaybackStartInfo(
					itemId = offen.sender,
					mediaSourceId = offen.quelle.id,
					liveStreamId = offen.quelle.liveStreamId,
					playSessionId = offen.sitzung,
					playMethod = PlayMethod.TRANSCODE,
					positionTicks = 0,
					canSeek = false,
					isPaused = false,
					isMuted = false,
					repeatMode = RepeatMode.REPEAT_NONE,
					playbackOrder = PlaybackOrder.DEFAULT,
				)
			)
		}
		while (true) {
			delay(MELDETAKT_MS)
			if (player?.isPlaying == true) versuch = 0
			val pause = player?.playWhenReady == false
			senden("Fortschritt") {
				api.playStateApi.reportPlaybackProgress(
					PlaybackProgressInfo(
						itemId = offen.sender,
						mediaSourceId = offen.quelle.id,
						liveStreamId = offen.quelle.liveStreamId,
						playSessionId = offen.sitzung,
						playMethod = PlayMethod.TRANSCODE,
						positionTicks = 0,
						canSeek = false,
						isPaused = pause,
						isMuted = false,
						repeatMode = RepeatMode.REPEAT_NONE,
						playbackOrder = PlaybackOrder.DEFAULT,
					)
				)
			}
		}
	}

	private suspend fun senden(was: String, ruf: suspend () -> Unit) {
		runCatching { withContext(Dispatchers.IO) { ruf() } }
			.onFailure { if (it is CancellationException) throw it else Timber.w(it, "KinoLel: Live $was") }
	}

	/** Player aus; der Server beendet Umwandlung und Senderstream. */
	private fun schliesse() {
		puffer?.cancel()
		steht = false
		player?.release()
		player = null
		strom?.let(::raeumeAuf)
		strom = null
	}

	private fun raeumeAuf(alt: Strom) {
		hintergrund.launch {
			if (alt.gemeldet) senden("Ende") {
				api.playStateApi.reportPlaybackStopped(
					PlaybackStopInfo(
						itemId = alt.sender,
						mediaSourceId = alt.quelle.id,
						liveStreamId = alt.quelle.liveStreamId,
						playSessionId = alt.sitzung,
						positionTicks = 0,
						failed = false,
					)
				)
			}
			alt.sitzung?.let { senden("Umwandlung beenden") { api.hlsSegmentApi.stopEncodingProcess(api.deviceInfo.id, it) } }
			alt.quelle.liveStreamId?.let { senden("Sender schließen") { api.mediaInfoApi.closeLiveStream(it) } }
		}
	}

	/** Abgerissen: bis zu dreimal neu verbinden, dann aufgeben. */
	private fun nochmal() {
		if (versuch >= VERSUCHE) return abbruch(R.string.msg_cannot_play)
		versuch++
		lauf?.cancel()
		schliesse()
		laedt = true
		lauf = lifecycleScope.launch {
			delay(PAUSE_JE_VERSUCH_MS * versuch)
			starte()
		}
	}

	private fun abbruch(meldung: Int) {
		context?.let { Utils.showToast(it, meldung) }
		beende()
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		val fokus = remember { FocusRequester() }
		ScreensaverLock(enabled = true)
		BackHandler(enabled = leiste && steht) { leiste = false }
		LaunchedEffect(Unit) { fokus.requestFocus() }
		LaunchedEffect(leisteNr, steht) {
			delay(LEISTE_MS)
			if (steht) leiste = false
		}

		Box(
			modifier = Modifier
				.fillMaxSize()
				.background(Color.Black)
				.focusRequester(fokus)
				.onKeyEvent { taste(it.key, it.type == KeyEventType.KeyDown) }
				.focusable()
		) {
			AndroidView(
				factory = { context ->
					PlayerView(context).apply {
						useController = false
						isFocusable = false
						descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
						keepScreenOn = true
					}
				},
				update = { it.player = player },
				onRelease = { it.player = null },
				modifier = Modifier.fillMaxSize(),
			)
			if (laedt) CircularProgressIndicator(color = KinoLelFarben.Lavendel, modifier = Modifier.size(56.dp).align(Alignment.Center))
			if (leiste) Leiste(modifier = Modifier.fillMaxSize())
		}
	}

	private fun taste(taste: Key, gedrueckt: Boolean): Boolean {
		val aktion: () -> Unit = when (taste) {
			Key.DirectionUp, Key.ChannelUp, Key.MediaNext -> ({ schalte(1) })
			Key.DirectionDown, Key.ChannelDown, Key.MediaPrevious -> ({ schalte(-1) })
			Key.MediaPlayPause -> ({ spielPause(); zeige() })
			Key.MediaPlay -> ({ player?.play(); zeige() })
			Key.MediaPause -> ({ player?.pause(); zeige() })
			Key.MediaStop -> ({ beende() })
			Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.DirectionLeft, Key.DirectionRight, Key.Info, Key.Menu -> ({ zeige() })
			else -> return false
		}
		if (gedrueckt) aktion()
		return true
	}

	@Composable
	private fun Leiste(modifier: Modifier) {
		val context = LocalContext.current
		val jetzt = sender
		var sendung by remember(jetzt?.id) { mutableStateOf<BaseItemDto?>(null) }
		LaunchedEffect(jetzt?.id, leisteNr) {
			if (jetzt != null) runCatching { LiveTv.laufende(LiveTv.programm(api)[jetzt.id]) }.onSuccess { sendung = it }
		}
		val uhr = remember { userPreferences[UserPreferences.clockBehavior].let { it == ClockBehavior.ALWAYS || it == ClockBehavior.IN_VIDEO } }

		Column(modifier = modifier, verticalArrangement = Arrangement.SpaceBetween) {
			Row(
				horizontalArrangement = Arrangement.SpaceBetween,
				modifier = Modifier
					.fillMaxWidth()
					.background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
					.padding(start = 48.dp, end = 48.dp, top = 27.dp, bottom = 40.dp),
			) {
				Column(modifier = Modifier.weight(1f)) {
					Text(jetzt?.name.orEmpty(), color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
					Text(sendung?.name.orEmpty(), color = KinoLelFarben.TextLeise, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
				}
				if (uhr) ToolbarClock(modifier = Modifier.padding(start = 24.dp))
			}
			Column(
				verticalArrangement = Arrangement.spacedBy(8.dp),
				modifier = Modifier
					.fillMaxWidth()
					.background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
					.padding(start = 48.dp, end = 48.dp, top = 48.dp, bottom = 32.dp),
			) {
				Text(zeitraum(context, sendung), color = Color.White, fontSize = 16.sp)
				LiveBalken(LiveTv.anteil(sendung), 4.dp, KinoLelFarben.Lavendel)
				Text(stringResource(R.string.kinolel_live_hilfe), color = KinoLelFarben.TextLeise, fontSize = 14.sp)
			}
		}
	}
}
