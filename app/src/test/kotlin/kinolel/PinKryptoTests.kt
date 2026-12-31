package org.jellyfin.androidtv.kinolel

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain

private class Probe(private val x: Int) : GeraeteSchluessel {
	override fun verschluesseln(daten: ByteArray) = byteArrayOf(x.toByte()) + daten.map { (it.toInt() xor x).toByte() }
	override fun entschluesseln(daten: ByteArray): ByteArray {
		check(daten[0] == x.toByte())
		return daten.drop(1).map { (it.toInt() xor x).toByte() }.toByteArray()
	}
}

class PinKryptoTests : FunSpec({
	val token = "0123456789abcdef0123456789abcdef"

	test("PBKDF2 entspricht dem bekannten Prüfwert") {
		PinKrypto.hex(PinKrypto.pbkdf2("password".toByteArray(), "salt".toByteArray(), 1)) shouldBe
			"120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b"
		PinKrypto.hex(PinKrypto.pbkdf2("password".toByteArray(), "salt".toByteArray(), 2)) shouldBe
			"ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43"
	}

	test("nur die richtige PIN öffnet") {
		for (geraet in listOf(null, Probe(77))) {
			val schutz = PinKrypto.verschluesseln(token, "4711", geraet)
			PinKrypto.entschluesseln(schutz, "4711", geraet) shouldBe token
			PinKrypto.entschluesseln(schutz, "4712", geraet) shouldBe null
			PinKrypto.entschluesseln(schutz, "0000", geraet) shouldBe null
		}
	}

	test("weder PIN noch Zugang stehen im Klartext, jedes Mal andere Daten") {
		val a = PinKrypto.verschluesseln(token, "4711", null)
		val b = PinKrypto.verschluesseln(token, "4711", null)
		a.toString() shouldNotContain token
		a.toString() shouldNotContain PinKrypto.hex(token.toByteArray())
		a.salz shouldNotBe b.salz
		a.daten shouldNotBe b.daten
	}

	test("anderes Gerät: verloren statt falsche PIN") {
		val schutz = PinKrypto.verschluesseln(token, "4711", Probe(77))
		shouldThrow<GeraeteSchluesselVerloren> { PinKrypto.entschluesseln(schutz, "4711", Probe(5)) }
	}

	test("Wartezeit: 5 Versuche frei, dann 1, 2, 4, 8, höchstens 15 Minuten") {
		(0..12).map { PinKrypto.wartezeit(it) / 60_000 } shouldBe listOf<Long>(0, 0, 0, 0, 0, 1, 2, 4, 8, 15, 15, 15, 15)
		PinKrypto.wartezeit(1000) shouldBe 15 * 60_000L
	}

	test("Restzeit: auch bei verstellter Uhr nie länger als vorgesehen") {
		val schutz = PinSchutz("", 1, "", false, fehler = 5, gesperrtBis = 1_000_000_000_000)
		PinKrypto.rest(schutz, 1_000_000_000_000 - 30_000) shouldBe 30_000
		PinKrypto.rest(schutz, 0) shouldBe 60_000
		PinKrypto.rest(schutz, 1_000_000_000_001) shouldBe 0
	}

	test("gültige PIN") {
		PinKrypto.gueltig("0000") shouldBe true
		listOf("", "123", "12345", "12a4", "١٢٣٤").forEach { PinKrypto.gueltig(it) shouldBe false }
	}
})
