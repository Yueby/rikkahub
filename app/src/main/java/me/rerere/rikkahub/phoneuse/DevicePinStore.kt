package me.rerere.rikkahub.phoneuse

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

private const val MIN_PIN_LENGTH = 4
private const val MAX_PIN_LENGTH = 16
private const val IV_BYTES = 12
private const val TAG_BYTES = 16
private const val KEY_ALIAS = "rikkahub_ex_device_pin_v1"
private const val KEY_STORE = "AndroidKeyStore"
private const val TRANSFORMATION = "AES/GCM/NoPadding"

internal fun validateNumericPin(pin: CharArray): Boolean =
    pin.size in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it in '0'..'9' }

internal interface DevicePinCipher {
    fun isHardwareBacked(): Boolean
    fun encrypt(pin: ByteArray): Pair<ByteArray, ByteArray>
    fun decrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray
    fun clearKey()
}

class DevicePinStore internal constructor(
    private val file: File,
    private val cipher: DevicePinCipher,
) {
    constructor(context: Context) : this(File(context.noBackupFilesDir, "device_pin.enc"), KeystoreDevicePinCipher())

    private val _hasPinFlow = MutableStateFlow(file.isFile)
    val hasPinFlow = _hasPinFlow.asStateFlow()

    fun hasPin(): Boolean = hasPinFlow.value

    @Synchronized
    fun isHardwareBacked(): Boolean = runCatching { cipher.isHardwareBacked() }.getOrDefault(false)

    @Synchronized
    fun savePin(pin: CharArray) {
        try {
            require(validateNumericPin(pin)) { "The device PIN must contain 4 to 16 ASCII digits." }
            val digits = ByteArray(pin.size) { pin[it].code.toByte() }
            try {
                val (iv, ciphertext) = cipher.encrypt(digits)
                try {
                    check(iv.size == IV_BYTES && ciphertext.size == digits.size + TAG_BYTES)
                    val temporary = File.createTempFile("device_pin_", ".tmp", file.parentFile)
                    try {
                        temporary.outputStream().use {
                            it.write(iv)
                            it.write(ciphertext)
                            it.fd.sync()
                        }
                        Files.move(
                            temporary.toPath(),
                            file.toPath(),
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING
                        )
                        _hasPinFlow.value = true
                    } finally {
                        temporary.delete()
                    }
                } finally {
                    iv.fill(0)
                    ciphertext.fill(0)
                }
            } finally {
                digits.fill(0)
            }
        } finally {
            pin.fill('\u0000')
        }
    }

    suspend fun <T> usePinBytes(block: suspend (ByteArray?) -> T): T {
        var digits: ByteArray? = null
        try {
            // Assign before returning across dispatchers so cancellation also wipes the buffer.
            withContext(Dispatchers.IO) { digits = readPin() }
            return block(digits)
        } finally {
            digits?.fill(0)
        }
    }

    @Synchronized
    private fun readPin(): ByteArray? {
        if (!file.isFile) return null
        val length = file.length()
        check(
            length in (IV_BYTES + TAG_BYTES + MIN_PIN_LENGTH).toLong()..(IV_BYTES + TAG_BYTES + MAX_PIN_LENGTH).toLong()
        ) {
            "Invalid encrypted device PIN file."
        }
        val iv = ByteArray(IV_BYTES)
        val ciphertext = ByteArray(length.toInt() - IV_BYTES)
        try {
            RandomAccessFile(file, "r").use {
                it.readFully(iv)
                it.readFully(ciphertext)
                check(it.read() == -1) { "Invalid encrypted device PIN file." }
            }
            return cipher.decrypt(iv, ciphertext)
        } finally {
            iv.fill(0)
            ciphertext.fill(0)
        }
    }

    @Synchronized
    fun clearPin() {
        try {
            if (file.isFile) {
                RandomAccessFile(file, "rw").use {
                    var remaining = it.length()
                    val zeros = ByteArray(IV_BYTES + TAG_BYTES + MAX_PIN_LENGTH)
                    while (remaining > 0) {
                        val count = minOf(remaining, zeros.size.toLong()).toInt()
                        it.write(zeros, 0, count)
                        remaining -= count
                    }
                    it.fd.sync()
                }
            }
        } finally {
            try {
                Files.deleteIfExists(file.toPath())
            } finally {
                try {
                    cipher.clearKey()
                } finally {
                    _hasPinFlow.value = file.isFile
                }
            }
        }
    }
}

private class KeystoreDevicePinCipher : DevicePinCipher {
    private fun keyStore() = KeyStore.getInstance(KEY_STORE).apply { load(null) }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = keyStore()
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEY_STORE).run {
                init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
                generateKey()
            }
    }

    override fun isHardwareBacked(): Boolean {
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: return false
        val factory = SecretKeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEY_STORE)
        val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
        } else {
            @Suppress("DEPRECATION")
            info.isInsideSecureHardware
        }
    }

    override fun encrypt(pin: ByteArray): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        return cipher.iv to cipher.doFinal(pin)
    }

    override fun decrypt(iv: ByteArray, ciphertext: ByteArray): ByteArray {
        val key = keyStore().getKey(KEY_ALIAS, null) as? SecretKey ?: error("Device PIN key is missing.")
        return Cipher.getInstance(TRANSFORMATION).run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * Byte.SIZE_BITS, iv))
            doFinal(ciphertext)
        }
    }

    override fun clearKey() {
        keyStore().deleteEntry(KEY_ALIAS)
    }
}
