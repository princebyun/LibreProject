package com.libreproject.core.common

import kotlin.coroutines.cancellation.CancellationException

/**
 * [runCatching] for suspend code: every failure becomes [Result.failure] except cancellation,
 * which is rethrown so a cancelled caller stops instead of handling a fake "failure".
 */
inline fun <T> suspendRunCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        Result.failure(failure)
    }
