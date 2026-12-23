package com.anon.sky.core

/**
 * Local safety policy. The model is never trusted to label risky actions correctly:
 * blocked UI targets, sensitive fields and workspace paths are checked on the device.
 */
object AgentSafetyPolicy {
    private val BLOCKED_TAP_WORDS = listOf(
        "send", "submit", "delete", "remove", "purchase",
        "transfer", "confirm", "place order", "checkout", "login", "log in",
        "sign in", "sign out", "password", "şifre", "sil", "gönder",
        "satın al", "havale", "onayla", "sipariş", "löschen", "entfernen",
        "senden", "verschicken", "kaufen", "bezahlen", "überweisen", "bestätigen",
        "bestellen", "anmelden", "abmelden", "passwort", "supprimer", "envoyer",
        "acheter", "payer", "confirmer", "commande", "continue", "weiter",
        "fortfahren", "ersetzen", "überschreiben", "replace", "overwrite",
        "sicherheitscode", "kartennummer", "çıkış", "mot de passe", "carte bancaire"
    )

    // Short words need whole-word matching; otherwise labels like "Paylaş" or "Dokun" would be blocked.
    private val BLOCKED_WORD_REGEX = Regex("(?i)(?<![\\p{L}])(ok|okay|yes|ja|pin|tan|buy|pay|öde)(?![\\p{L}])")

    private val SENSITIVE_FIELD_WORDS = listOf(
        "password", "passcode", "verification code", "credit card",
        "card number", "iban", "bank", "şifre", "parola", "doğrulama kodu",
        "kart numarası", "passwort", "sicherheitscode", "kartennummer",
        "mot de passe", "carte bancaire"
    )
    private val SENSITIVE_WORD_REGEX = Regex("(?i)(?<![\\p{L}])(pin|otp|tan|cvv)(?![\\p{L}])")

    private val DELETE_INTENT_WORDS = listOf(
        "sil", "kaldır", "temizle", "delete", "remove", "erase", "löschen", "supprimer"
    )

    fun isBlockedTap(label: String): Boolean =
        BLOCKED_TAP_WORDS.any { label.contains(it, ignoreCase = true) } ||
            BLOCKED_WORD_REGEX.containsMatchIn(label)

    fun isSensitiveField(label: String): Boolean =
        SENSITIVE_FIELD_WORDS.any { label.contains(it, ignoreCase = true) } ||
            SENSITIVE_WORD_REGEX.containsMatchIn(label)

    fun taskExplicitlyRequestsDelete(task: String): Boolean =
        DELETE_INTENT_WORDS.any { task.contains(it, ignoreCase = true) }

    /**
     * High-impact steps need an explicit on-screen confirmation from the user
     * before the engine executes them. Password fields stay hard-blocked elsewhere.
     */
    fun requiresApproval(step: AgentStep): Boolean {
        if (step.action in setOf(AgentAction.TAP, AgentAction.DOUBLE_TAP, AgentAction.LONG_PRESS) &&
            isBlockedTap(step.target)
        ) return true
        return when (step.action) {
            AgentAction.DELETE_PATH, AgentAction.GITHUB_PUSH,
            AgentAction.GITHUB_PR, AgentAction.RUN_COMMAND, AgentAction.RESTORE_FILE -> true
            AgentAction.GITHUB_BRANCH, AgentAction.GITHUB_ACTIONS -> step.value.isNotBlank()
            else -> false
        }
    }

    fun sanitizeStep(step: AgentStep): AgentStep {
        val floor = when (step.action) {
            AgentAction.WAIT, AgentAction.INSPECT_SCREEN, AgentAction.LIST_FILES,
            AgentAction.READ_FILE, AgentAction.BACK, AgentAction.HOME, AgentAction.RECENTS,
            AgentAction.OPEN_URL, AgentAction.OPEN_APP, AgentAction.OPEN_PREVIEW,
            AgentAction.GITHUB_REPOS, AgentAction.GITHUB_READ -> AgentRisk.LOW
            AgentAction.DELETE_PATH, AgentAction.GITHUB_PUSH, AgentAction.GITHUB_BRANCH,
            AgentAction.GITHUB_PR, AgentAction.GITHUB_ACTIONS, AgentAction.RUN_COMMAND,
            AgentAction.RESTORE_FILE -> AgentRisk.HIGH
            else -> AgentRisk.MEDIUM
        }
        return step.copy(
            description = step.description.take(400),
            target = step.target.take(240),
            value = step.value.take(MAX_VALUE_LENGTH),
            risk = if (step.risk.ordinal >= floor.ordinal) step.risk else floor
        )
    }

    /** Normalizes a relative workspace path. Returns null for absolute, traversal or empty paths. */
    fun sanitizeWorkspacePath(raw: String): String? {
        val cleaned = raw.trim().replace('\\', '/').trim('/')
        if (cleaned.isEmpty() || cleaned.length > 400) return null
        if (cleaned.contains('\u0000')) return null
        val parts = cleaned.split('/').filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        if (parts.any { it == "." || it == ".." || it.contains(':') || it.length > 150 }) return null
        return parts.joinToString("/")
    }

    /** Returns a plain, filesystem-safe basename (never a path), or null when unusable. */
    fun sanitizeFileName(raw: String): String? {
        val base = raw.trim().replace('\\', '/').substringAfterLast('/')
        val filtered = base.filter { it.isLetterOrDigit() || it in "._- ()+" }.trim().take(100)
        if (filtered.isBlank() || filtered == "." || filtered == "..") return null
        return filtered
    }

    const val MAX_VALUE_LENGTH = 16_000
}
