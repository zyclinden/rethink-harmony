/*
 * Copyright 2026 RethinkDNS and its authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.celzero.bravedns.service

import com.celzero.bravedns.util.Logger
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.SecureRandom
import java.security.spec.KeySpec
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Stores and verifies the app-lock PIN/password.
 *
 * The password itself is never stored: only a PBKDF2WithHmacSHA256 hash + a per-install
 * random salt are persisted, inside [EncryptedSharedPreferences] when available. If the
 * encrypted prefs cannot be created (rare keystore failure), a plain [SharedPreferences]
 * (MODE_PRIVATE) is used instead - the stored value is still just a salted hash, never
 * the plaintext password.
 *
 * Also tracks consecutive verification failures and enforces a short lockout after
 * [MAX_FAIL_COUNT] wrong attempts.
 */
class AppLockManager(private val context: Context) {

    companion object {
        private const val TAG = "AppLockMgr"
        private const val PREF_FILE_NAME = "app_lock_secure_prefs"

        private const val KEY_HASH = "pin_hash"
        private const val KEY_SALT = "pin_salt"
        private const val KEY_ITERATIONS = "pin_iterations"
        private const val KEY_FAIL_COUNT = "pin_fail_count"
        private const val KEY_LOCKOUT_UNTIL = "pin_lockout_until"

        private const val PBKDF2_ALGO = "PBKDF2WithHmacSHA256"
        private const val PBKDF2_ITERATIONS = 12000
        private const val KEY_LENGTH_BITS = 256
        private const val SALT_LENGTH_BYTES = 16

        const val MAX_FAIL_COUNT = 5
        const val LOCKOUT_DURATION_MS = 60_000L
    }

    private val prefs: SharedPreferences by lazy { buildPrefs() }

    private fun buildPrefs(): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context.applicationContext,
                PREF_FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            Logger.w(TAG, "$TAG failed to create encrypted prefs, falling back to plain prefs: ${e.message}")
            context.applicationContext.getSharedPreferences(PREF_FILE_NAME, Context.MODE_PRIVATE)
        }
    }

    /** True if a password/PIN has already been configured. */
    fun isSet(): Boolean {
        return prefs.contains(KEY_HASH) && prefs.contains(KEY_SALT)
    }

    /** Hashes and persists [plain] as the new app-lock password; resets fail/lockout state. */
    fun setPassword(plain: String): Boolean {
        if (plain.isBlank()) {
            Logger.w(TAG, "$TAG refusing to set a blank password")
            return false
        }
        return try {
            val salt = ByteArray(SALT_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
            val hash = pbkdf2(plain, salt, PBKDF2_ITERATIONS)
            prefs.edit {
                putString(KEY_HASH, encode(hash))
                putString(KEY_SALT, encode(salt))
                putInt(KEY_ITERATIONS, PBKDF2_ITERATIONS)
                putInt(KEY_FAIL_COUNT, 0)
                putLong(KEY_LOCKOUT_UNTIL, 0L)
            }
            Logger.i(TAG, "$TAG password set")
            true
        } catch (e: Exception) {
            Logger.e(TAG, "$TAG err setting password: ${e.message}", e)
            false
        }
    }

    /**
     * Verifies [plain] against the stored hash. Returns false (without checking the
     * password) while a lockout from prior failures is still in effect.
     */
    fun verify(plain: String): Boolean {
        if (isLockedOut()) {
            Logger.w(TAG, "$TAG verify attempted during lockout")
            return false
        }

        if (!isSet()) return false

        return try {
            val storedHash = decode(prefs.getString(KEY_HASH, null) ?: return false)
            val salt = decode(prefs.getString(KEY_SALT, null) ?: return false)
            val iterations = prefs.getInt(KEY_ITERATIONS, PBKDF2_ITERATIONS)
            val computed = pbkdf2(plain, salt, iterations)
            val matched = storedHash.contentEquals(computed)
            if (matched) {
                onVerifySuccess()
            } else {
                onVerifyFailure()
            }
            matched
        } catch (e: Exception) {
            Logger.e(TAG, "$TAG err verifying password: ${e.message}", e)
            false
        }
    }

    /** Clears the stored password, fail count, and lockout state. */
    fun clear() {
        prefs.edit {
            remove(KEY_HASH)
            remove(KEY_SALT)
            remove(KEY_ITERATIONS)
            remove(KEY_FAIL_COUNT)
            remove(KEY_LOCKOUT_UNTIL)
        }
        Logger.i(TAG, "$TAG password cleared")
    }

    /** True while the lockout window (after [MAX_FAIL_COUNT] failures) is still active. */
    fun isLockedOut(): Boolean {
        val until = prefs.getLong(KEY_LOCKOUT_UNTIL, 0L)
        return until > System.currentTimeMillis()
    }

    /** Milliseconds remaining in the current lockout, or 0 if not locked out. */
    fun lockoutRemainingMillis(): Long {
        val until = prefs.getLong(KEY_LOCKOUT_UNTIL, 0L)
        val remaining = until - System.currentTimeMillis()
        return if (remaining > 0) remaining else 0L
    }

    private fun onVerifySuccess() {
        prefs.edit {
            putInt(KEY_FAIL_COUNT, 0)
            putLong(KEY_LOCKOUT_UNTIL, 0L)
        }
    }

    private fun onVerifyFailure() {
        val fails = prefs.getInt(KEY_FAIL_COUNT, 0) + 1
        prefs.edit {
            putInt(KEY_FAIL_COUNT, fails)
            if (fails >= MAX_FAIL_COUNT) {
                putLong(KEY_LOCKOUT_UNTIL, System.currentTimeMillis() + LOCKOUT_DURATION_MS)
                putInt(KEY_FAIL_COUNT, 0)
            }
        }
        Logger.w(TAG, "$TAG verify failed, fail count: $fails")
    }

    private fun pbkdf2(plain: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec: KeySpec = PBEKeySpec(plain.toCharArray(), salt, iterations, KEY_LENGTH_BITS)
        val factory = SecretKeyFactory.getInstance(PBKDF2_ALGO)
        return factory.generateSecret(spec).encoded
    }

    private fun encode(bytes: ByteArray): String =
        android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)

    private fun decode(s: String): ByteArray =
        android.util.Base64.decode(s, android.util.Base64.NO_WRAP)
}
