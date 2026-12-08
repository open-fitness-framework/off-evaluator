package org.openfitnessframework.off.evaluator.db;

import org.jspecify.annotations.Nullable;

/**
 * Result of a migration run.
 *
 * @param migrationsApplied number of migrations applied in this run
 * @param schemaVersion version of the newest applied migration, {@code null} while there is none
 */
public record MigrationOutcome(int migrationsApplied, @Nullable String schemaVersion) {}
