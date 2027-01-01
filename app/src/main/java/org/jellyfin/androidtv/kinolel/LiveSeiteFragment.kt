package org.jellyfin.androidtv.kinolel

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import kotlinx.coroutines.delay
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.shared.toolbar.ToolbarClock
import org.jellyfin.androidtv.util.getTimeFormatter
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.android.ext.android.inject
import timber.log.Timber
import java.util.UUID

private const val TAKT_MS = 60_000L
private const val SPALTEN = 2

/** Senderseite: Nummer, Name, laufende Sendung mit Fortschritt und die nächste – OK schaltet ein. */
class LiveSeiteFragment : Fragment() {
	private val api by inject<ApiClient>()
	private val navigationRepository by inject<NavigationRepository>()

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		var sender by remember { mutableStateOf<List<BaseItemDto>?>(null) }
		var fehler by remember { mutableStateOf(false) }
		var programm by remember { mutableStateOf<Map<UUID, List<BaseItemDto>>>(emptyMap()) }

		LaunchedEffect(Unit) {
			while (true) {
				if (sender == null) runCatching { LiveTv.sender(api) }
					.onSuccess { sender = it; fehler = false }
					.onFailure { Timber.w(it, "KinoLel: Live-TV-Sender"); fehler = true }
				runCatching { LiveTv.programm(api) }
					// Kopie, damit auch der Fortschritt der laufenden Sendungen neu gezeichnet wird
					.onSuccess { programm = it.toMap() }
					.onFailure { Timber.w(it, "KinoLel: Live-TV-Programm") }
				delay(TAKT_MS)
			}
		}

		Column(modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp)) {
			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.SpaceBetween,
				modifier = Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 10.dp),
			) {
				Text(stringResource(R.string.home_section_livetv), color = KinoLelFarben.Text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
				ToolbarClock()
			}
			val liste = sender
			when {
				liste == null && fehler -> Hinweis(stringResource(R.string.kinolel_keine_verbindung))
				liste == null -> Unit
				liste.isEmpty() -> Hinweis(stringResource(R.string.kinolel_live_leer))
				else -> Sender(liste, programm) { navigationRepository.navigate(Destinations.liveSpieler(it.id)) }
			}
		}
	}
}

@Composable
private fun Hinweis(text: String) =
	Text(text, color = KinoLelFarben.TextLeise, fontSize = 18.sp, modifier = Modifier.padding(top = 24.dp))

@Composable
private fun Sender(sender: List<BaseItemDto>, programm: Map<UUID, List<BaseItemDto>>, waehle: (BaseItemDto) -> Unit) {
	val fokus = remember { FocusRequester() }
	val start = remember(sender) { sender.firstOrNull { it.id == LiveTv.zuletzt } ?: sender.first() }

	LaunchedEffect(sender) {
		LiveTv.zuletzt = null
		runCatching { fokus.requestFocus() }
	}

	Column(
		verticalArrangement = Arrangement.spacedBy(8.dp),
		modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 27.dp),
	) {
		sender.chunked(SPALTEN).forEach { reihe ->
			Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(horizontal = 4.dp)) {
				reihe.forEach { s ->
					Kachel(
						sender = s,
						sendungen = programm[s.id],
						waehle = { waehle(s) },
						modifier = Modifier.weight(1f).then(if (s.id == start.id) Modifier.focusRequester(fokus) else Modifier),
					)
				}
				if (reihe.size < SPALTEN) Spacer(Modifier.weight(1f))
			}
		}
	}
}

@Composable
private fun Kachel(sender: BaseItemDto, sendungen: List<BaseItemDto>?, waehle: () -> Unit, modifier: Modifier) {
	val context = LocalContext.current
	val beruehrung = remember { MutableInteractionSource() }
	val fokus by beruehrung.collectIsFocusedAsState()
	val form = RoundedCornerShape(10.dp)
	val jetzt = LiveTv.laufende(sendungen)
	val dann = LiveTv.naechste(sendungen)
	val leise = if (fokus) Color(0xFFDDE1F5) else KinoLelFarben.TextLeise
	val titel = jetzt?.name ?: stringResource(R.string.kinolel_live_ohne)

	Row(
		verticalAlignment = Alignment.CenterVertically,
		modifier = modifier
			.height(78.dp)
			.clip(form)
			.background(if (fokus) KinoLelFarben.Knopf else Color(0x0FFFFFFF))
			.border(2.dp, if (fokus) KinoLelFarben.Lavendel else Color.Transparent, form)
			.clickable(interactionSource = beruehrung, indication = null, onClick = waehle)
			.semantics { contentDescription = "${sender.nummer} ${sender.name}, $titel" }
			.padding(horizontal = 14.dp),
	) {
		Text(
			sender.nummer,
			color = if (fokus) Color.White else Color(0xFF8F96AA),
			fontSize = 20.sp,
			fontWeight = FontWeight.SemiBold,
			modifier = Modifier.width(36.dp),
		)
		Column(modifier = Modifier.weight(1f)) {
			Row {
				Zeile(sender.name.orEmpty(), leise, 12.sp, Modifier.weight(1f))
				Zeile(zeitraum(context, jetzt), leise, 12.sp)
			}
			Zeile(titel, Color.White, 16.sp, gewicht = FontWeight.SemiBold)
			if (jetzt != null) LiveBalken(LiveTv.anteil(jetzt), 3.dp, if (fokus) Color.White else KinoLelFarben.Lavendel, Modifier.padding(vertical = 3.dp))
			Zeile(dann?.let { "${uhrzeit(context, it)}  ${it.name}" }.orEmpty(), leise, 12.sp)
		}
	}
}

@Composable
private fun Zeile(text: String, farbe: Color, groesse: TextUnit, modifier: Modifier = Modifier, gewicht: FontWeight? = null) =
	Text(text, color = farbe, fontSize = groesse, fontWeight = gewicht, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier)

@Composable
internal fun LiveBalken(anteil: Float, hoehe: Dp, farbe: Color, modifier: Modifier = Modifier) {
	val form = RoundedCornerShape(hoehe)
	Box(modifier.fillMaxWidth().height(hoehe).clip(form).background(Color(0x2EFFFFFF))) {
		Box(Modifier.fillMaxWidth(anteil).fillMaxHeight().background(farbe))
	}
}

private fun uhrzeit(context: Context, sendung: BaseItemDto): String =
	sendung.startDate?.let { context.getTimeFormatter().format(it) }.orEmpty()

internal fun zeitraum(context: Context, sendung: BaseItemDto?): String {
	val von = sendung?.startDate ?: return ""
	val bis = sendung.endDate ?: return ""
	return context.getTimeFormatter().run { "${format(von)} – ${format(bis)}" }
}
