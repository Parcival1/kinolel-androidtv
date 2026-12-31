package org.jellyfin.androidtv.kinolel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.integration.LeanbackChannelWorker
import org.jellyfin.androidtv.ui.base.Icon
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.list.ListButton
import org.jellyfin.androidtv.ui.base.list.ListSection
import org.jellyfin.androidtv.ui.navigation.focus.focusKey
import org.jellyfin.androidtv.ui.settings.composable.SettingsColumn
import org.koin.compose.koinInject

/** Einstellungen > Profil-PIN: PIN des angemeldeten Profils festlegen, ändern, entfernen. */
@Composable
fun SettingsProfilPinScreen() {
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	val sperre = koinInject<ProfilSperre>()
	val workManager = koinInject<WorkManager>()
	val session by koinInject<SessionRepository>().currentSession.collectAsState()
	val nutzer by koinInject<UserRepository>().currentUser.collectAsState()
	val stand by sperre.stand.collectAsState()
	val hatPin = remember(session, stand) { session?.let { sperre.hatPin(it.serverId, it.userId) } == true }

	// Kanäle auf dem Google-TV-Startbildschirm: mit PIN leeren, ohne PIN wieder füllen
	fun kanaele() { workManager.enqueue(OneTimeWorkRequestBuilder<LeanbackChannelWorker>().build()) }

	SettingsColumn {
		item {
			ListSection(
				overlineContent = { Text(nutzer?.name.orEmpty().uppercase()) },
				headingContent = { Text(stringResource(R.string.kinolel_pin)) },
				captionContent = { Text(stringResource(if (hatPin) R.string.kinolel_pin_an else R.string.kinolel_pin_erklaerung)) },
			)
		}

		val s = session
		if (s != null) {
			item {
				ListButton(
					leadingContent = { Icon(painterResource(R.drawable.ic_kinolel_schloss), contentDescription = null) },
					headingContent = { Text(stringResource(if (hatPin) R.string.kinolel_pin_aendern else R.string.kinolel_pin_festlegen)) },
					onClick = {
						fun neu() = PinEingabe.festlegen(context, sperre, s.serverId, s.userId) { kanaele() }
						if (hatPin) PinEingabe.entsperren(
							context, sperre, s.serverId, s.userId,
							titel = context.getString(R.string.kinolel_pin_alte), vergessen = null, danach = ::neu,
						) else neu()
					},
					modifier = Modifier.focusKey("pin_festlegen"),
				)
			}

			if (hatPin) item {
				ListButton(
					leadingContent = { Icon(painterResource(R.drawable.ic_delete), contentDescription = null) },
					headingContent = { Text(stringResource(R.string.kinolel_pin_entfernen)) },
					onClick = {
						PinEingabe.entsperren(
							context, sperre, s.serverId, s.userId,
							titel = context.getString(R.string.kinolel_pin_entfernen), vergessen = null,
						) {
							scope.launch { if (sperre.entfernen(s.serverId, s.userId)) kanaele() }
						}
					},
					modifier = Modifier.focusKey("pin_entfernen"),
				)
			}
		}
	}
}
