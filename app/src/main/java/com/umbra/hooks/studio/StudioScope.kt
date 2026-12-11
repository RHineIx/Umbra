package com.umbra.hooks.studio

import io.github.libxposed.service.XposedService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun ensureScope(
    targets: List<String>,
    read: suspend () -> Set<String>,
    request: suspend (List<String>) -> Unit,
): Set<String> {
    val current = read()
    val missing = targets.distinct().filterNot(current::contains)
    if (missing.isEmpty()) return current
    request(missing)
    val confirmed = read()
    check(confirmed.containsAll(targets)) { "Some apps are still outside the scope. You can retry from this card." }
    return confirmed
}

internal suspend fun requestApproval(service: XposedService, missing: List<String>, reply: CompletableDeferred<Unit>) {
    withContext(Dispatchers.IO) {
        service.requestScope(missing, object : XposedService.OnScopeEventListener {
            override fun onScopeRequestApproved(approved: List<String>) { reply.complete(Unit) }
            override fun onScopeRequestFailed(message: String) {
                reply.completeExceptionally(IllegalStateException("LSPosed did not approve the request: $message"))
            }
        })
    }
    check(withTimeoutOrNull(90_000) { reply.await(); true } == true) {
        "Approval is still unconfirmed. Check the LSPosed notification, then retry."
    }
}
