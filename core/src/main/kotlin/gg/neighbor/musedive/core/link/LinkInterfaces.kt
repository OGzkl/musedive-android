// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.link

import java.io.IOException

/** The WebSocket to the Muse VM, as the session needs it. The app implements it with OkHttp. */
interface LinkSocket {
    /** Sends one binary message. */
    suspend fun send(bytes: ByteArray)

    /** The next binary message; text messages are skipped. Throws [LinkClosedException] once the socket is gone. */
    suspend fun receive(): ByteArray

    fun close()
}

/**
 * The socket closed or never opened. [httpStatus] is the status of a refused upgrade (401 means the VM token is
 * stale, 403 that Muse refuses this gadget), null for a dropped connection.
 */
class LinkClosedException(message: String, val httpStatus: Int? = null) : IOException(message)

fun interface LinkSocketFactory {
    /** Starts connecting; failures surface from the socket's first [LinkSocket.receive]. */
    fun open(url: String, headers: List<Pair<String, String>>): LinkSocket
}

class HttpRequest(
    val method: String,
    val url: String,
    val headers: List<Pair<String, String>>,
    val body: ByteArray? = null,
) {
    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
}

class HttpReply(val status: Int, val body: ByteArray,
    val headers: List<gg.neighbor.musedive.core.muse.MuseHeader> = emptyList()) {
    fun header(name: String) = headers.firstOrNull { it.key.equals(name, true) }?.value
}

/** Plain HTTPS to the Muse REST API (`/fetch_vms`, token refresh). The app implements it with OkHttp. */
fun interface MuseHttp {
    /** Null when the request could not be made at all (no network, timeout). */
    suspend fun send(request: HttpRequest): HttpReply?
}
