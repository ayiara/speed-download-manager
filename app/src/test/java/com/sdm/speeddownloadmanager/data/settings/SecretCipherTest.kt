package com.sdm.speeddownloadmanager.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class SecretCipherTest {

    private fun newTestAesKey(): SecretKey {
        val gen = KeyGenerator.getInstance("AES")
        gen.init(256)
        return gen.generateKey()
    }

    @Test
    fun encryptAndDecrypt_roundTripWithRandomIv() {
        val key = newTestAesKey()
        val secret = "s3cr3t-pr0xy-p@ssw0rd!"

        val enc1 = SecretCipher.encrypt(secret) { key }
        val enc2 = SecretCipher.encrypt(secret) { key }

        assertTrue(enc1.startsWith(SecretCipher.ENCRYPTED_PREFIX))
        assertTrue(enc2.startsWith(SecretCipher.ENCRYPTED_PREFIX))
        assertNotEquals("Each encryption must use a fresh random IV", enc1, enc2)
        assertNotEquals(secret, enc1)

        assertEquals(secret, SecretCipher.decrypt(enc1) { key })
        assertEquals(secret, SecretCipher.decrypt(enc2) { key })
    }

    @Test
    fun decrypt_preservesLegacyPlaintextAndHandlesWrongKey() {
        val keyA = newTestAesKey()
        val keyB = newTestAesKey()

        assertEquals("legacy-plain-password", SecretCipher.decrypt("legacy-plain-password") { keyA })
        assertEquals("", SecretCipher.decrypt("") { keyA })

        val enc = SecretCipher.encrypt("secret") { keyA }
        assertEquals("", SecretCipher.decrypt(enc) { keyB })
    }
}
