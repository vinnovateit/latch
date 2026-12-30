package com.vinnovateit.latch.core.runtime

import com.vinnovateit.latch.core.mp.JFile

enum class AcquisitionFailureReason(val isTransitional: Boolean) {
    IO_ERROR(false),
    OWNER_START_FAILED(false),
    INCOMPATIBLE_PROTOCOL(false),
    METADATA_UNAVAILABLE(true),
    TOKEN_UNAVAILABLE(true),
    OWNER_TRANSITIONING(true),
}

sealed interface AcquireResult {
    data class Owner(val coordinator: InstanceCoordinator) : AcquireResult
    data class Existing(val client: InstanceClient, val metadata: OwnerMetadata) : AcquireResult
    data class Failure(val message: String, val reason: AcquisitionFailureReason) : AcquireResult
}

/**
 * IPC client for the owning latch process. The constructor stays an
 * implementation detail of each platform actual; shared code only sends.
 */
expect class InstanceClient {
    suspend fun send(
        command: RuntimeCommand,
        arguments: Map<String, String> = emptyMap(),
    ): InstanceResponse
}

/**
 * Single-instance coordinator. Constructors differ per platform (raw fds
 * vs Windows sockets) and stay private to the actuals; shared code enters
 * through [tryAcquire] and reads [port].
 */
expect class InstanceCoordinator {
    val port: Int

    companion object {
        fun tryAcquire(
            dataDir: JFile,
            ownerKind: OwnerKind,
            handler: suspend (InstanceRequest) -> InstanceResponse,
        ): AcquireResult
    }
}
