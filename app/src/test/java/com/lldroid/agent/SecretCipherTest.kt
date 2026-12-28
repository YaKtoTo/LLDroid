package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretCipherTest {
    @Test
    fun recognizesEncryptedEnvelopePrefix() {
        assertTrue(SecretCipher.isEncrypted("enc1:AAAA"))
        assertFalse(SecretCipher.isEncrypted("sk-plain-key"))
        assertFalse(SecretCipher.isEncrypted(""))
        assertFalse(SecretCipher.isEncrypted(null))
    }

    @Test
    fun readSecretKeepsEmptyAndLegacyPlaintext() {
        assertEquals("", SecretCipher.readSecret(""))
        assertEquals("legacy-plain", SecretCipher.readSecret("legacy-plain"))
        assertNull(SecretCipher.decrypt("legacy-plain"))
    }

    @Test
    fun detectsCorruptedEncryptedSecret() {
        assertTrue(SecretCipher.isCorrupted("enc1:AAAA"))
        assertFalse(SecretCipher.isCorrupted("legacy-plain"))
        assertFalse(SecretCipher.isCorrupted(""))
        assertFalse(SecretCipher.isCorrupted(null))
    }
}
