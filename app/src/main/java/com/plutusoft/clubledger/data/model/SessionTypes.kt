package com.plutusoft.clubledger.data.model

/**
 * Canonical sessionType vocabulary for attendance records.
 *
 * Every writer — member self-report, captain batch quick-mark, seed data,
 * any future importer — stores these exact uppercase values; readers (list
 * rows, filter chips, icons, colors, CSV) switch on them. Mixed-case or
 * synonym variants fragment the taxonomy and fall through styling defaults.
 */
object SessionTypes {
    const val TRAINING = "TRAINING"
    const val MATCH = "MATCH"
    const val TOURNAMENT = "TOURNAMENT"
    const val FRIENDLY = "FRIENDLY"
    const val SOCIAL = "SOCIAL"

    /** Chip order for pickers; new kinds are added here only. */
    val ALL = listOf(TRAINING, MATCH, TOURNAMENT, FRIENDLY, SOCIAL)

    /** Title-case label for display; stored values stay uppercase. */
    fun display(type: String): String =
        type.lowercase().replaceFirstChar { it.uppercase() }
}
