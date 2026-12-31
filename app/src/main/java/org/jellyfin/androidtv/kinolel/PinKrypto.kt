package org.jellyfin.androidtv.kinolel

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Mit der Profil-PIN verschlüsselter Zugang eines Profils (liegt im AuthenticationStore statt des Zugangsschlüssels).
 * Die PIN selbst steht nirgends: Ob sie stimmt, zeigt nur, ob sich [daten] entschlüsseln lässt.
 */
@Serializable
data class PinSchutz(
	@SerialName("salz") val salz: String,
	@SerialName("runden") val runden: Int,
	@SerialName("daten") val daten: String,
	/** true: zusätzlich mit einem Schlüssel dieses Geräts (Android Keystore) verschlüsselt */
	@SerialName("geraet") val geraet: Boolean,
	@SerialName("fehler") val fehler: Int = 0,
	@SerialName("gesperrt_bis") val gesperrtBis: Long = 0,
)

/** Zweite Hülle um die Daten: Schlüssel, der das Gerät nicht verlässt. */
interface GeraeteSchluessel {
	fun verschluesseln(daten: ByteArray): ByteArray
	fun entschluesseln(daten: ByteArray): ByteArray
}

/** Der Geräteschlüssel passt nicht (mehr), z. B. nach Wiederherstellung auf einem anderen Gerät. */
class GeraeteSchluesselVerloren(ursache: Throwable) : Exception(ursache)

/** Rechenteil der Profil-PIN, ohne Android – damit per Unit-Test prüfbar. */
object PinKrypto {
	const val LAENGE = 4
	const val RUNDEN = 30_000
	const val FREIE_VERSUCHE = 5
	private const val MINUTE = 60_000L
	private const val HOECHSTENS = 15 * MINUTE
	private const val IV_LAENGE = 12

	fun gueltig(pin: String) = pin.length == LAENGE && pin.all { it in '0'..'9' }

	/** Wartezeit nach [fehler] falschen Eingaben: ab der fünften 1, 2, 4, 8, höchstens 15 Minuten. */
	fun wartezeit(fehler: Int): Long {
		if (fehler < FREIE_VERSUCHE) return 0
		val stufe = (fehler - FREIE_VERSUCHE).coerceAtMost(10)
		return (MINUTE shl stufe).coerceAtMost(HOECHSTENS)
	}

	/** Noch zu wartende Zeit; nie länger als vorgesehen, auch wenn die Uhr des Fernsehers verstellt war. */
	fun rest(schutz: PinSchutz, jetzt: Long): Long =
		if (schutz.gesperrtBis <= jetzt) 0 else (schutz.gesperrtBis - jetzt).coerceAtMost(wartezeit(schutz.fehler))

	fun verschluesseln(token: String, pin: String, geraet: GeraeteSchluessel?): PinSchutz {
		require(gueltig(pin))
		val salz = ByteArray(16).also { SecureRandom().nextBytes(it) }
		val iv = ByteArray(IV_LAENGE).also { SecureRandom().nextBytes(it) }
		val cipher = Cipher.getInstance("AES/GCM/NoPadding")
		cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(pbkdf2(pin.toByteArray(), salz, RUNDEN), "AES"), GCMParameterSpec(128, iv))
		val innen = iv + cipher.doFinal(token.toByteArray())
		return PinSchutz(
			salz = hex(salz),
			runden = RUNDEN,
			daten = hex(geraet?.verschluesseln(innen) ?: innen),
			geraet = geraet != null,
		)
	}

	/** Zugangsschlüssel, oder null bei falscher PIN. */
	@Throws(GeraeteSchluesselVerloren::class)
	fun entschluesseln(schutz: PinSchutz, pin: String, geraet: GeraeteSchluessel?): String? {
		val innen = try {
			val daten = bytes(schutz.daten)
			if (schutz.geraet) requireNotNull(geraet).entschluesseln(daten) else daten
		} catch (e: Exception) {
			throw GeraeteSchluesselVerloren(e)
		}
		return try {
			val cipher = Cipher.getInstance("AES/GCM/NoPadding")
			cipher.init(
				Cipher.DECRYPT_MODE,
				SecretKeySpec(pbkdf2(pin.toByteArray(), bytes(schutz.salz), schutz.runden), "AES"),
				GCMParameterSpec(128, innen, 0, IV_LAENGE)
			)
			String(cipher.doFinal(innen, IV_LAENGE, innen.size - IV_LAENGE))
		} catch (_: GeneralSecurityException) {
			null
		}
	}

	/** PBKDF2-HMAC-SHA256, 32 Byte (ein Block). Selbst gerechnet, weil Android das erst ab Version 8 mitbringt. */
	fun pbkdf2(passwort: ByteArray, salz: ByteArray, runden: Int): ByteArray {
		val mac = Mac.getInstance("HmacSHA256")
		mac.init(SecretKeySpec(passwort, "HmacSHA256"))
		var u = mac.doFinal(salz + byteArrayOf(0, 0, 0, 1))
		val ergebnis = u.copyOf()
		repeat(runden - 1) {
			u = mac.doFinal(u)
			for (i in ergebnis.indices) ergebnis[i] = (ergebnis[i].toInt() xor u[i].toInt()).toByte()
		}
		return ergebnis
	}

	fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
	fun bytes(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
