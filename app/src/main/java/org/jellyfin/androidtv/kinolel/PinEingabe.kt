package org.jellyfin.androidtv.kinolel

import android.content.Context
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.base.button.ButtonDefaults
import org.jellyfin.androidtv.ui.base.dialog.DialogBase
import java.util.UUID

/** Eine PIN-Abfrage. [pruefen] gibt null zurück, wenn alles stimmt, sonst den Text für die Fehlerzeile. */
class PinAnfrage(
	val titel: String,
	val text: String,
	val vergessen: (() -> Unit)? = null,
	val pruefen: suspend (pin: String) -> String?,
)

object PinEingabe {
	private val _anfrage = MutableStateFlow<PinAnfrage?>(null)
	val anfrage = _anfrage.asStateFlow()

	fun zeigen(anfrage: PinAnfrage) { _anfrage.value = anfrage }

	/** Nur diese Abfrage schließen – eine inzwischen gezeigte Folgeabfrage (PIN wiederholen) bleibt. */
	fun schliessen(anfrage: PinAnfrage) { _anfrage.compareAndSet(anfrage, null) }

	fun alleSchliessen() { _anfrage.value = null }

	/** Profil entsperren (Profilauswahl) bzw. alte PIN prüfen (Einstellungen). */
	fun entsperren(
		context: Context,
		sperre: ProfilSperre,
		server: UUID,
		user: UUID,
		titel: String,
		vergessen: (() -> Unit)?,
		danach: () -> Unit,
	) = zeigen(PinAnfrage(titel, context.getString(R.string.kinolel_pin_eingeben), vergessen) { pin ->
		when (val e = sperre.entsperren(server, user, pin)) {
			ProfilSperre.Ergebnis.Ok -> { danach(); null }
			ProfilSperre.Ergebnis.Falsch -> context.getString(R.string.kinolel_pin_falsch)
			ProfilSperre.Ergebnis.Verloren -> context.getString(R.string.kinolel_pin_verloren)
			is ProfilSperre.Ergebnis.Warten -> context.getString(R.string.kinolel_pin_warten, ((e.ms + 59_999) / 60_000).toInt())
		}
	})

	/** Neue PIN zweimal eingeben und festlegen. */
	fun festlegen(context: Context, sperre: ProfilSperre, server: UUID, user: UUID, danach: () -> Unit) {
		fun erste(hinweis: String) {
			zeigen(PinAnfrage(context.getString(R.string.kinolel_pin_neu), hinweis) { neu ->
				zeigen(PinAnfrage(context.getString(R.string.kinolel_pin_wiederholen), context.getString(R.string.kinolel_pin_wiederholen_text)) { nochmal ->
					when {
						nochmal != neu -> { erste(context.getString(R.string.kinolel_pin_ungleich)); null }
						sperre.festlegen(server, user, neu) -> { danach(); null }
						else -> context.getString(R.string.kinolel_pin_fehlgeschlagen)
					}
				})
				null
			})
		}
		erste(context.getString(R.string.kinolel_pin_neu_text))
	}
}

@Composable
fun PinEingabeAnzeige() {
	val anfrage by PinEingabe.anfrage.collectAsState()
	anfrage?.let { a -> key(a) { PinDialog(a) } }
}

@Composable
private fun PinDialog(anfrage: PinAnfrage) {
	var pin by remember { mutableStateOf("") }
	var fehler by remember { mutableStateOf<String?>(null) }
	var prueft by remember { mutableStateOf(false) }
	val scope = rememberCoroutineScope()
	val startFokus = remember { FocusRequester() }

	fun ziffer(z: Char) {
		if (prueft || pin.length >= PinKrypto.LAENGE) return
		fehler = null
		pin += z
		if (pin.length < PinKrypto.LAENGE) return
		prueft = true
		scope.launch {
			val meldung = anfrage.pruefen(pin)
			if (meldung == null) PinEingabe.schliessen(anfrage)
			else {
				fehler = meldung
				pin = ""
				prueft = false
			}
		}
	}

	fun loeschen() {
		if (!prueft) pin = pin.dropLast(1)
	}

	DialogBase(visible = true, onDismissRequest = { PinEingabe.schliessen(anfrage) }) {
		Column(
			horizontalAlignment = Alignment.CenterHorizontally,
			modifier = Modifier
				.width(460.dp)
				.clip(RoundedCornerShape(18.dp))
				.background(KinoLelFarben.Dialog)
				.border(1.dp, KinoLelFarben.DialogRand, RoundedCornerShape(18.dp))
				.padding(horizontal = 32.dp, vertical = 22.dp)
				.semantics { contentDescription = "kinolel.pin" }
				// Zifferntasten der Fernbedienung
				.onPreviewKeyEvent { ereignis ->
					val taste = ereignis.nativeKeyEvent
					val z = when (taste.keyCode) {
						in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0' + (taste.keyCode - KeyEvent.KEYCODE_0)
						in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> '0' + (taste.keyCode - KeyEvent.KEYCODE_NUMPAD_0)
						else -> null
					}
					when {
						z != null -> {
							if (taste.action == KeyEvent.ACTION_DOWN && taste.repeatCount == 0) ziffer(z)
							true
						}

						taste.keyCode == KeyEvent.KEYCODE_DEL -> {
							if (taste.action == KeyEvent.ACTION_DOWN) loeschen()
							true
						}

						else -> false
					}
				},
		) {
			Text(anfrage.titel, color = KinoLelFarben.Text, fontSize = 24.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
			Spacer(Modifier.height(6.dp))
			Text(
				text = fehler ?: anfrage.text,
				color = if (fehler != null) Color(0xFFFF9A9A) else KinoLelFarben.TextLeise,
				fontSize = 16.sp,
				lineHeight = 21.sp,
				textAlign = TextAlign.Center,
			)
			Spacer(Modifier.height(16.dp))
			Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
				repeat(PinKrypto.LAENGE) { i ->
					Box(
						Modifier
							.size(16.dp)
							.clip(CircleShape)
							.background(if (i < pin.length) KinoLelFarben.Lavendel else Color.Transparent)
							.border(2.dp, KinoLelFarben.Lavendel, CircleShape)
					)
				}
			}
			Spacer(Modifier.height(16.dp))
			val loeschenText = stringResource(R.string.kinolel_pin_loeschen)
			listOf("123", "456", "789", " 0<").forEach { reihe ->
				Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 8.dp)) {
					reihe.forEach { z ->
						if (z == ' ') Spacer(Modifier.width(84.dp))
						else Button(
							onClick = { if (z == '<') loeschen() else ziffer(z) },
							colors = ButtonDefaults.colors(
								containerColor = KinoLelFarben.GrundHell,
								contentColor = KinoLelFarben.Text,
								focusedContainerColor = KinoLelFarben.Lavendel,
								focusedContentColor = KinoLelFarben.Grund,
							),
							modifier = Modifier
								.width(84.dp)
								.then(if (z == '<') Modifier.semantics { contentDescription = loeschenText } else Modifier)
								.then(if (z == '1') Modifier.focusRequester(startFokus) else Modifier),
						) {
							Text(if (z == '<') "⌫" else z.toString(), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
						}
					}
				}
			}
			anfrage.vergessen?.let { vergessen ->
				Spacer(Modifier.height(4.dp))
				Button(onClick = {
					PinEingabe.schliessen(anfrage)
					vergessen()
				}) { Text(stringResource(R.string.kinolel_pin_vergessen), fontSize = 16.sp) }
			}
		}

		LaunchedEffect(Unit) {
			delay(150) // erst nach dem Einblenden (wie KinoLelDialog)
			runCatching { startFokus.requestFocus() }
		}
	}
}
