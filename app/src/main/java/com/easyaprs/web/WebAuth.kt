package com.easyaprs.web

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Access control for the web page. A browser signs in once with the access code shown in the app's
 * Settings and then carries a random session token in a cookie. Wrong codes lock sign-in for a while,
 * so the code cannot be guessed by trying them all. A new code signs every browser out.
 */
class WebAuth(
    initialCode: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val random = SecureRandom()
    private val sessions = mutableMapOf<String, Long>() // token -> last used
    private var failures = 0
    private var lockedUntilMs = 0L

    @Volatile var code: String = initialCode
        private set

    sealed interface LoginResult {
        data class Ok(val token: String) : LoginResult
        data object WrongCode : LoginResult
        data class Locked(val retryInSec: Long) : LoginResult
    }

    @Synchronized
    fun login(attempt: String): LoginResult {
        val now = clock()
        if (now < lockedUntilMs) return LoginResult.Locked((lockedUntilMs - now + 999) / 1000)
        if (!constantTimeEquals(attempt.trim(), code)) {
            failures++
            if (failures >= MAX_FAILURES) {
                failures = 0
                lockedUntilMs = now + LOCKOUT_MS
                return LoginResult.Locked(LOCKOUT_MS / 1000)
            }
            return LoginResult.WrongCode
        }
        failures = 0
        val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        sessions[token] = now
        // Keep the table small: forget the least recently used sessions.
        if (sessions.size > MAX_SESSIONS) {
            sessions.entries.sortedBy { it.value }.take(sessions.size - MAX_SESSIONS).forEach { sessions.remove(it.key) }
        }
        return LoginResult.Ok(token)
    }

    @Synchronized
    fun isValid(token: String?): Boolean {
        if (token == null) return false
        val now = clock()
        val last = sessions[token] ?: return false
        if (now - last > SESSION_IDLE_MS) {
            sessions.remove(token)
            return false
        }
        sessions[token] = now
        return true
    }

    @Synchronized
    fun logout(token: String?) {
        if (token != null) sessions.remove(token)
    }

    /** Replaces the code and signs every browser out. */
    @Synchronized
    fun changeCode(newCode: String) {
        code = newCode
        sessions.clear()
        failures = 0
        lockedUntilMs = 0
    }

    private fun constantTimeEquals(a: String, b: String) =
        MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    companion object {
        const val CODE_LENGTH = 8
        const val MAX_FAILURES = 5
        const val LOCKOUT_MS = 60_000L
        const val MAX_SESSIONS = 20
        const val SESSION_IDLE_MS = 7 * 24 * 3600_000L

        fun newCode(random: SecureRandom = SecureRandom()): String =
            (1..CODE_LENGTH).map { '0' + random.nextInt(10) }.joinToString("")
    }
}
