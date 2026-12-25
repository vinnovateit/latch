package com.vinnovateit.latch.core.portal

import com.vinnovateit.latch.core.mp.ioDispatcher
import com.vinnovateit.latch.core.platform.CredentialStore
import com.vinnovateit.latch.core.platform.HttpTransport
import kotlinx.coroutines.withContext

sealed interface EnrollmentResult {
    /** Credentials were saved; [validatedOnline] is true when verified against the portal first. */
    data class Saved(val validatedOnline: Boolean) : EnrollmentResult
    data object InvalidCredentials : EnrollmentResult
    data class ValidationFailed(val cause: Throwable?) : EnrollmentResult
    data class SaveFailed(val cause: Throwable?) : EnrollmentResult
}

/**
 * Shared credential enrollment ladder: when online, validate against the
 * publicly reachable account host before saving; when offline, save without
 * blocking setup. Never touches the captive-portal login path.
 */
suspend fun enrollCredentials(
    userId: String,
    password: String,
    credentials: CredentialStore,
    httpTransport: HttpTransport,
    validateWhenOnline: Boolean = true
): EnrollmentResult {
    if (!validateWhenOnline || !httpTransport.isOnline()) {
        return credentials.save(userId, password).fold(
            onSuccess = { EnrollmentResult.Saved(validatedOnline = false) },
            onFailure = { EnrollmentResult.SaveFailed(it) }
        )
    }

    val validation = withContext(ioDispatcher) {
        PortalHistoryClient(httpTransport).validateCredentials(userId, password)
    }
    return when {
        validation.isFailure -> EnrollmentResult.ValidationFailed(validation.exceptionOrNull())
        validation.getOrNull() == false -> EnrollmentResult.InvalidCredentials
        else -> credentials.save(userId, password).fold(
            onSuccess = { EnrollmentResult.Saved(validatedOnline = true) },
            onFailure = { EnrollmentResult.SaveFailed(it) }
        )
    }
}
