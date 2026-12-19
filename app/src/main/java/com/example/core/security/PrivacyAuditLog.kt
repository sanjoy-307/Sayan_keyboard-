package com.example.core.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AuditRoute {
    ON_DEVICE_ONLY,
    CLOUD_GEMINI_APPROVED,
    BLOCKED_SENSITIVE_DATA,
    BLOCKED_INCOGNITO,
    BLOCKED_CLOUD_DISABLED
}

data class PrivacyAuditEntry(
    val id: Long,
    val timestampMs: Long,
    val action: String,
    val route: AuditRoute,
    val detail: String
)

object PrivacyAuditLog {
    private val _entries = MutableStateFlow<List<PrivacyAuditEntry>>(emptyList())
    val entries: StateFlow<List<PrivacyAuditEntry>> = _entries.asStateFlow()
    private var counter = 0L

    @Synchronized
    fun record(action: String, route: AuditRoute, detail: String) {
        val next = PrivacyAuditEntry(
            id = ++counter,
            timestampMs = System.currentTimeMillis(),
            action = action,
            route = route,
            detail = detail
        )
        _entries.value = (listOf(next) + _entries.value).take(50)
    }

    @Synchronized
    fun clear() {
        _entries.value = emptyList()
    }
}
