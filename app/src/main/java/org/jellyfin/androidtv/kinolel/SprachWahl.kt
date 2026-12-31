package org.jellyfin.androidtv.kinolel

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.base.button.ButtonDefaults

/** „Deutsch · Magyar · English“ auf der Anmeldeseite und bei der Profilauswahl. */
@Composable
fun SprachWahl() {
	val activity = LocalActivity.current ?: return
	val aktuell = Sprache.geraet(activity)
	Row(
		horizontalArrangement = Arrangement.spacedBy(8.dp),
		modifier = Modifier.focusGroup(),
	) {
		Sprache.AUSWAHL.forEach { (kuerzel, name) ->
			Button(
				onClick = { if (kuerzel != aktuell) Sprache.waehlen(activity, kuerzel) },
				colors = if (kuerzel == aktuell) ButtonDefaults.colors(
					containerColor = KinoLelFarben.Knopf,
					contentColor = KinoLelFarben.Text,
				) else ButtonDefaults.colors(),
			) { Text(name, fontSize = 16.sp) }
		}
	}
}

/** Dieselbe Auswahl als Dialog (Einstellungen). */
fun sprachDialog(activity: Activity) {
	val aktuell = Sprache.geraet(activity)
	KinoLelMeldungen.zeigen(
		KinoLelMeldung(
			titel = "Sprache · Nyelv · Language",
			text = "",
			kennung = "kinolel.sprache",
			knoepfe = Sprache.AUSWAHL.map { (kuerzel, name) ->
				KinoLelKnopf(name, haupt = kuerzel == aktuell, kennung = "kinolel.sprache.$kuerzel") {
					if (kuerzel != aktuell) Sprache.waehlen(activity, kuerzel)
				}
			},
		)
	)
}
