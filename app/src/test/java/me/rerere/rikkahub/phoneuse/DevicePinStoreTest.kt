package me.rerere.rikkahub.phoneuse

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class DevicePinStoreTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun `only four to sixteen ASCII digits are valid`() {
        (4..16).forEach { assertTrue(validateNumericPin("0123456789012345".take(it).toCharArray())) }
        listOf("", "123", "12345678901234567", "12a4", "１２３４", "١٢٣٤", " 1234", "1234\n", "+1234").forEach {
            assertFalse(validateNumericPin(it.toCharArray()))
        }
    }

    @Test
    fun `serializes IV and authenticated ciphertext and clears memory after use`() = runTest {
        val file = File(directory.root, "device_pin.enc")
        val cipher = TestCipher()
        val store = DevicePinStore(file, cipher)
        val original = "001234".toCharArray()
        store.savePin(original)
        assertTrue(original.all { it == '\u0000' })
        assertTrue(cipher.encryptionInput!!.all { it == 0.toByte() })
        assertTrue(store.hasPinFlow.value)
        assertEquals(12 + 6 + 16, file.length().toInt())

        val reloaded = DevicePinStore(file, cipher)
        val decrypted = reloaded.usePinBytes {
            assertArrayEquals("001234".encodeToByteArray(), it)
            it!!
        }
        assertArrayEquals(ByteArray(6), decrypted)

        var observed: ByteArray? = null
        val failure = runCatching {
            reloaded.usePinBytes {
                observed = it
                error("test")
            }
        }.exceptionOrNull()
        assertEquals("test", failure?.message)
        assertArrayEquals(ByteArray(6), observed)
    }

    @Test
    fun `rejecting a replacement still clears the supplied array`() = runTest {
        val store = DevicePinStore(File(directory.root, "device_pin.enc"), TestCipher())
        store.savePin("9876".toCharArray())
        val invalid = "12a4".toCharArray()
        assertTrue(runCatching { store.savePin(invalid) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(invalid.all { it == '\u0000' })
        store.usePinBytes { assertArrayEquals("9876".encodeToByteArray(), it) }
    }

    @Test
    fun `clear deletes file and key and publishes absence`() = runTest {
        val file = File(directory.root, "device_pin.enc")
        val cipher = TestCipher()
        val store = DevicePinStore(file, cipher)
        assertNull(store.usePinBytes { it })
        store.savePin("1234".toCharArray())
        store.clearPin()
        store.clearPin()

        assertFalse(file.exists())
        assertFalse(store.hasPin())
        assertFalse(store.hasPinFlow.value)
        assertTrue(cipher.cleared)
        assertNull(store.usePinBytes { it })
    }

    @Test
    fun softwareKeyMintAndUnknownSecurityLevelsStillAllowEncryptedStorage() = runTest {
        val file = File(directory.root, "device_pin.enc")
        val cipher = TestCipher()
        val store = DevicePinStore(file, cipher)
        assertFalse(store.isHardwareBacked())
        store.savePin("9876".toCharArray())
        assertFalse(store.isHardwareBacked())
        store.usePinBytes { assertArrayEquals("9876".encodeToByteArray(), it) }
        cipher.hardware = true
        assertTrue(store.isHardwareBacked())
        cipher.hardware = null
        assertFalse(store.isHardwareBacked())
        store.usePinBytes { assertArrayEquals("9876".encodeToByteArray(), it) }
        store.clearPin()
        assertFalse(store.isHardwareBacked())
    }

    private class TestCipher : DevicePinCipher {
        var hardware: Boolean? = false
        override fun isHardwareBacked() = !cleared && checkNotNull(hardware)

        private val key = SecretKeySpec(ByteArray(32), "AES")
        var encryptionInput: ByteArray? = null
        var cleared = false

        override fun encrypt(pin: ByteArray): Pair<ByteArray, ByteArray> {
            encryptionInput = pin
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return cipher.iv to cipher.doFinal(pin)
        }

        override fun decrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray = Cipher.getInstance(
            "AES/GCM/NoPadding"
        ).run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            doFinal(ciphertext)
        }

        override fun clearKey() {
            cleared = true
        }
    }
}
