@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.vinnovateit.latch.desktop.platform

import com.vinnovateit.latch.core.platform.Logger
import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import platform.posix.memset
import platform.windows.BOOL
import platform.windows.CloseHandle
import platform.windows.CreateEventW
import platform.windows.DWORD
import platform.windows.FreeLibrary
import platform.windows.GetProcAddress
import platform.windows.HANDLE
import platform.windows.HANDLEVar
import platform.windows.LoadLibraryW
import platform.windows.OVERLAPPED
import platform.windows.ResetEvent
import platform.windows.WAIT_OBJECT_0
import platform.windows.WaitForSingleObject

private typealias NotifyAddrChangeFn = CFunction<(CPointer<HANDLEVar>?, CPointer<OVERLAPPED>?) -> DWORD>
private typealias CancelIpChangeNotifyFn = CFunction<(CPointer<OVERLAPPED>?) -> BOOL>

/**
 * Listens for Windows IP address and route changes via iphlpapi's NotifyAddrChange.
 * Wakes the Wi-Fi polling loop immediately instead of waiting for the full poll interval.
 */
internal class WindowsIpChangeNotifier(
    private val scope: CoroutineScope,
    private val logger: Logger,
) {
    private companion object {
        const val TAG = "WindowsIpChangeNotifier"
        const val WAIT_SLICE_MS: DWORD = 1_000u
        const val RETRY_DELAY_MS = 1_000L
        const val ERROR_IO_PENDING: DWORD = 997u
    }

    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null

    fun start(): Channel<Unit> {
        if (job != null) return wakeups
        job = scope.launch(Dispatchers.IO) {
            val module = LoadLibraryW("iphlpapi.dll")
            if (module == null) {
                logger.w(TAG, "Unable to load iphlpapi.dll; falling back to interval polling.")
                return@launch
            }
            val notifyAddrChange = GetProcAddress(module, "NotifyAddrChange")
                ?.reinterpret<NotifyAddrChangeFn>()
            val cancelIpChangeNotify = GetProcAddress(module, "CancelIPChangeNotify")
                ?.reinterpret<CancelIpChangeNotifyFn>()
            if (notifyAddrChange == null || cancelIpChangeNotify == null) {
                logger.w(TAG, "iphlpapi.dll missing NotifyAddrChange exports; falling back to interval polling.")
                FreeLibrary(module)
                return@launch
            }

            val eventHandle: HANDLE? = CreateEventW(null, 1, 0, null)
            if (eventHandle == null) {
                logger.w(TAG, "CreateEventW failed; falling back to interval polling.")
                FreeLibrary(module)
                return@launch
            }

            try {
                memScoped {
                    val handleOut = alloc<HANDLEVar>()
                    val overlapped = alloc<OVERLAPPED>()
                    while (isActive) {
                        ResetEvent(eventHandle)
                        memset(overlapped.ptr, 0, sizeOf<OVERLAPPED>().convert())
                        overlapped.hEvent = eventHandle

                        val rc = notifyAddrChange.invoke(handleOut.ptr, overlapped.ptr)
                        if (rc != ERROR_IO_PENDING && rc != 0u) {
                            logger.d(TAG, "NotifyAddrChange returned $rc; retrying.")
                            delay(RETRY_DELAY_MS)
                            continue
                        }

                        var signaled = false
                        while (isActive) {
                            val waited = WaitForSingleObject(eventHandle, WAIT_SLICE_MS)
                            if (waited == WAIT_OBJECT_0) {
                                signaled = true
                                wakeups.trySend(Unit)
                                break
                            }
                        }
                        if (!signaled) {
                            cancelIpChangeNotify.invoke(overlapped.ptr)
                        }
                    }
                }
            } finally {
                CloseHandle(eventHandle)
                FreeLibrary(module)
            }
        }
        return wakeups
    }

    fun stop() {
        job?.cancel()
        job = null
        wakeups.close()
    }
}
