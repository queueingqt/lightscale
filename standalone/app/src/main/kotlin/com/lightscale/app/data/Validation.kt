package com.lightscale.app.data

import java.net.URI

/**
 * Input checks. Each returns null when the value is acceptable, otherwise the
 * message to show the user.
 */
object Validation {
    private val hostnamePattern = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
    private val keyPattern = Regex("^[A-Za-z0-9._-]{8,256}$")

    fun hostname(value: String): String? =
        if (hostnamePattern.matches(value)) null else "Use 1-63 lowercase letters, digits or hyphens."

    /** Empty is valid: it selects the standard control service. */
    fun controlUrl(value: String): String? {
        if (value.isEmpty()) return null
        val uri = runCatching { URI(value) }.getOrNull()
        val ok = uri != null &&
            (uri.scheme == "https" || uri.scheme == "http") &&
            !uri.host.isNullOrEmpty()
        return if (ok) null else "Enter the full address, including http or https."
    }

    /** Accepts any key shape: hosted keys and self-hosted pre-auth keys differ. */
    fun authKey(value: String): String? =
        if (keyPattern.matches(value.trim())) null else "That does not look like an auth key."

    fun forwardName(value: String): String? =
        if (value.isBlank() || value.length > 32) "Use 1-32 characters." else null

    fun destination(value: String): String? =
        if (splitDestination(value) != null) null else "Use host:port, for example a device name and a port."

    /** Non-privileged ports only: an app cannot listen below 1024. */
    fun localPort(value: String): String? =
        if (value.trim().toIntOrNull() in 1024..65535) null else "Use a port from 1024 to 65535."

    /** Splits `host:port`, or returns null if it is not one. */
    fun splitDestination(value: String): Pair<String, Int>? {
        val v = value.trim()
        val colon = v.lastIndexOf(':')
        if (colon <= 0 || colon == v.length - 1) return null
        val host = v.substring(0, colon)
        val port = v.substring(colon + 1).toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        if (host.any { it.isWhitespace() || it == '/' }) return null
        return host to port
    }
}
