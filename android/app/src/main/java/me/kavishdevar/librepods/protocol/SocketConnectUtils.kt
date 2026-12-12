/*
    LibrePods - AirPods liberated from Apple’s ecosystem
    Copyright (C) 2025 LibrePods contributors

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>.
*/

package me.kavishdevar.librepods.protocol

import android.annotation.SuppressLint
import android.bluetooth.BluetoothSocket
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/**
 * Connects a [BluetoothSocket] with a hard timeout that actively closes the underlying
 * socket on timeout or coroutine cancellation so blocking native `connect()` calls
 * never deadlock callers or mutexes.
 */
@SuppressLint("MissingPermission")
suspend fun connectSocketWithTimeout(
    socket: BluetoothSocket,
    timeoutMs: Long
): Result<Unit> {
    val result = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<Result<Unit>> { cont ->
            val finished = AtomicBoolean(false)

            cont.invokeOnCancellation {
                if (finished.compareAndSet(false, true)) {
                    try {
                        socket.close()
                    } catch (_: Exception) {
                    }
                }
            }

            thread(start = true, isDaemon = true, name = "bt-socket-connect") {
                try {
                    socket.connect()
                    if (finished.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(Result.success(Unit))
                    } else {
                        try {
                            socket.close()
                        } catch (_: Exception) {
                        }
                    }
                } catch (e: Exception) {
                    try {
                        socket.close()
                    } catch (_: Exception) {
                    }
                    if (finished.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(Result.failure(e))
                    }
                }
            }
        }
    }

    if (result == null) {
        try {
            socket.close()
        } catch (_: Exception) {
        }
        return Result.failure(IOException("Socket connect timed out after ${timeoutMs}ms"))
    }
    return result
}
