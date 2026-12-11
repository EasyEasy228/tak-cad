package com.takdispatch.core.models

enum class UnitStatus(val wire: String) {
    INACTIVE("INACTIVE"),
    PATROL("PATROL"),
    ASSIGNED("ASSIGNED");

    companion object {
        fun fromWire(raw: String?, fallback: UnitStatus = INACTIVE): UnitStatus {
            val norm = raw?.trim()?.uppercase() ?: return fallback
            return entries.firstOrNull { it.wire == norm } ?: fallback
        }
    }
}

enum class IncidentPriority(val wire: String) {
    NORMAL("NORMAL"),
    URGENT("URGENT"),
    EMERGENCY("EMERGENCY");

    companion object {
        fun fromWire(raw: String?, fallback: IncidentPriority = NORMAL): IncidentPriority {
            val norm = raw?.trim()?.uppercase() ?: return fallback
            return entries.firstOrNull { it.wire == norm } ?: fallback
        }
    }
}

enum class IncidentState(val wire: String) {
    UNVERIFIED("UNVERIFIED"),
    PENDING("PENDING"),
    EN_ROUTE("EN_ROUTE"),
    ON_SCENE("ON_SCENE"),
    CLOSED("CLOSED");

    companion object {
        fun fromWire(raw: String?, fallback: IncidentState = PENDING): IncidentState {
            val norm = raw?.trim()?.uppercase() ?: return fallback
            return entries.firstOrNull { it.wire == norm } ?: fallback
        }
    }
}
