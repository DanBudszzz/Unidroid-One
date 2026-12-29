package dev.unidroid.updates

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class FixesTest {
    private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private fun sign(b: ByteArray) = Base64.getEncoder().encode(Signature.getInstance("SHA256withECDSA").run { initSign(keys.private); update(b); sign() })
    private fun list(file: String = "bridge-3.dll", format: Int = 1) = """{"format":$format,"number":3,"date":"2027-01-02","firstApp":45,"lastApp":46,"repairs":["Sound in X"],"parts":[{"name":"bridge.dll","file":"$file","sha256":"aa"},{"name":"other","file":"x","sha256":"b"}]}""".toByteArray()

    @Test fun aRealOneIsRead() { val f = Fixes.read(list(), sign(list()) + "\n".toByteArray(), keys.public); assertEquals(3, f.number); assertEquals(listOf("bridge.dll"), f.parts.map { it.name }); assertTrue(f.fits(45) && f.fits(46)); assertFalse(f.fits(44) || f.fits(47)) }
    private fun refused(what: () -> Unit) = assertThrows(IllegalArgumentException::class.java) { what() }
    @Test fun anythingElseIsNot() {
        refused { Fixes.read(list("bridge-4.dll"), sign(list()), keys.public) }; refused { Fixes.read(list(), "nonsense".toByteArray(), keys.public) }; refused { Fixes.read(list(), ByteArray(0), keys.public) }
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair(); refused { Fixes.read(list(), sign(list()), other.public) }
        for (l in listOf(list("../x"), list(".hidden"), list("a/b"), list(format = 2))) refused { Fixes.read(l, sign(l), keys.public) }
    }
}
