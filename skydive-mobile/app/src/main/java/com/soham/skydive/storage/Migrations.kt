package com.soham.skydive.storage

import androidx.room.migration.Migration

/**
 * Explicit Room migration registry for SKYDIVE MOBILE.
 * Destructive fallback is intentionally NOT enabled so committed local conversations,
 * tasks, memory, and registered models survive schema upgrades.
 *
 * Add future migrations here (e.g., MIGRATION_1_2) and cover every step with
 * a MigrationTestHelper test against exported schemas under app/schemas/.
 */
object SkydiveMigrations {
    val ALL: Array<Migration> = arrayOf(
        // Example future slot: MIGRATION_1_2
    )
}
