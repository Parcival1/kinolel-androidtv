package org.jellyfin.androidtv.kinolel

import android.os.SystemClock
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.auth.store.AuthenticationStore
import org.jellyfin.androidtv.preference.TelemetryPreferences
import timber.log.Timber
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Profil-PIN (Lel 31.12.2026: „… dass man die einzelnen Profile lokal mit einer PIN verschlüsseln kann“).
 *
 * Gilt nur auf diesem Fernseher. Mit PIN steht der Zugangsschlüssel des Profils nur noch verschlüsselt im Speicher; nach
 * richtiger Eingabe liegt er im Arbeitsspeicher, bis das Profil gewechselt oder die App länger verlassen wird.
 */
class ProfilSperre(
	private val store: AuthenticationStore,
	private val telemetrie: TelemetryPreferences,
) {
	sealed interface Ergebnis {
		data object Ok : Ergebnis
		data object Falsch : Ergebnis
		data class Warten(val ms: Long) : Ergebnis
		/** Nicht mehr entschlüsselbar – nur neu anmelden hilft */
		data object Verloren : Ergebnis
	}

	companion object {
		const val PAUSE_MS = 5 * 60_000L
		private const val EXTERN_HOECHSTENS_MS = 4 * 60 * 60_000L
	}

	private val mutex = Mutex()
	private val offen = ConcurrentHashMap<UUID, String>()
	private val geraet = KeystoreSchluessel()

	private val _stand = MutableStateFlow(0)
	/** Zählt bei jeder Änderung an einer PIN hoch (damit sich die Einstellungsseite erneuert). */
	val stand = _stand.asStateFlow()

	/** Beim nächsten Anzeigen der Profile gleich nach der PIN des zuletzt benutzten Profils fragen (App-Start, Pause). */
	@Volatile
	var sofortFragen = true

	/** Ein Film läuft in einer anderen App (externer Player). */
	@Volatile
	var externerPlayer = false

	@Volatile
	private var verlassenUm = 0L

	fun hatPin(server: UUID, user: UUID) = store.getUser(server, user)?.pin != null
	fun token(user: UUID): String? = offen[user]
	fun gesperrt(server: UUID, user: UUID) = hatPin(server, user) && offen[user] == null

	fun vergessen() = offen.clear()
	fun vergessen(user: UUID) { offen.remove(user) }

	suspend fun entsperren(server: UUID, user: UUID, pin: String): Ergebnis = withContext(Dispatchers.Default) {
		mutex.withLock {
			val eintrag = store.getUser(server, user)
			val schutz = eintrag?.pin ?: return@withLock Ergebnis.Verloren
			val jetzt = System.currentTimeMillis()
			PinKrypto.rest(schutz, jetzt).let { if (it > 0) return@withLock Ergebnis.Warten(it) }

			// Versuch zuerst zählen, dann prüfen: App beenden umgeht die Sperre nicht
			val fehler = schutz.fehler + 1
			val warten = PinKrypto.wartezeit(fehler)
			val gezaehlt = schutz.copy(fehler = fehler, gesperrtBis = if (warten > 0) jetzt + warten else 0)
			if (!store.putUser(server, user, eintrag.copy(pin = gezaehlt))) return@withLock Ergebnis.Falsch

			val token = try {
				PinKrypto.entschluesseln(schutz, pin, geraet)
			} catch (e: GeraeteSchluesselVerloren) {
				Timber.w("KinoLel-PIN: Geräteschlüssel passt nicht (${e.cause?.javaClass?.simpleName})")
				return@withLock Ergebnis.Verloren
			}
			if (token == null) return@withLock if (warten > 0) Ergebnis.Warten(warten) else Ergebnis.Falsch

			store.putUser(server, user, eintrag.copy(pin = schutz.copy(fehler = 0, gesperrtBis = 0)))
			offen[user] = token
			Ergebnis.Ok
		}
	}

	/** PIN festlegen oder ändern; das Profil muss offen sein. */
	suspend fun festlegen(server: UUID, user: UUID, pin: String): Boolean = withContext(Dispatchers.Default) {
		mutex.withLock {
			val eintrag = store.getUser(server, user) ?: return@withLock false
			val token = eintrag.accessToken ?: offen[user] ?: return@withLock false
			val schutz = runCatching { PinKrypto.verschluesseln(token, pin, geraet) }
				.mapCatching { it.also { probe -> check(PinKrypto.entschluesseln(probe, pin, geraet) == token) } }
				.getOrElse {
					// Manche Geräte haben einen defekten Schlüsselspeicher -> dann nur mit der PIN
					Timber.w("KinoLel-PIN: ohne Geräteschlüssel (${it.javaClass.simpleName})")
					PinKrypto.verschluesseln(token, pin, null)
				}
			if (!store.putUser(server, user, eintrag.copy(accessToken = null, pin = schutz))) return@withLock false
			offen[user] = token
			// Fehlerberichte merken sich sonst eine Kopie des Zugangsschlüssels
			telemetrie[TelemetryPreferences.crashReportToken] = ""
			_stand.update { it + 1 }
			true
		}
	}

	/** PIN entfernen; das Profil muss offen sein. */
	suspend fun entfernen(server: UUID, user: UUID): Boolean = withContext(Dispatchers.Default) {
		mutex.withLock {
			val eintrag = store.getUser(server, user) ?: return@withLock false
			val token = offen[user] ?: return@withLock false
			if (!store.putUser(server, user, eintrag.copy(accessToken = token, pin = null))) return@withLock false
			offen.remove(user)
			_stand.update { it + 1 }
			true
		}
	}

	// Pause: elapsedRealtime läuft auch weiter, während der Fernseher schläft
	fun verlassen() { verlassenUm = SystemClock.elapsedRealtime() }

	/** App wieder im Vordergrund: true, wenn die Pause so lang war, dass die PIN neu verlangt wird. */
	fun zurueckNachPause(musikLaeuft: Boolean): Boolean {
		val seit = verlassenUm
		verlassenUm = 0
		if (seit == 0L) return false
		val pause = SystemClock.elapsedRealtime() - seit
		return when {
			musikLaeuft -> false
			externerPlayer -> pause > EXTERN_HOECHSTENS_MS
			else -> pause > PAUSE_MS
		}
	}
}

/** AES-Schlüssel im Android Keystore: verlässt das Gerät nicht, eine kopierte Datei ist damit wertlos. */
private class KeystoreSchluessel : GeraeteSchluessel {
	private val name = "kinolel_profil_pin"
	private val art = "AES/GCM/NoPadding"

	private fun vorhanden(): SecretKey? =
		KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(name, null) as? SecretKey

	private fun neu(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
		init(
			KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
				.setBlockModes(KeyProperties.BLOCK_MODE_GCM)
				.setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
				.setKeySize(256)
				.build()
		)
		generateKey()
	}

	override fun verschluesseln(daten: ByteArray): ByteArray = Cipher.getInstance(art).run {
		init(Cipher.ENCRYPT_MODE, vorhanden() ?: neu())
		iv + doFinal(daten)
	}

	override fun entschluesseln(daten: ByteArray): ByteArray = Cipher.getInstance(art).run {
		init(Cipher.DECRYPT_MODE, checkNotNull(vorhanden()) { "kein Geräteschlüssel" }, GCMParameterSpec(128, daten, 0, 12))
		doFinal(daten, 12, daten.size - 12)
	}
}
