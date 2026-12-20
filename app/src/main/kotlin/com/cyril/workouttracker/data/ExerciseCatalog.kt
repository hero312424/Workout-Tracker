package com.cyril.workouttracker.data

import java.util.Locale

data class CatalogExercise(
  val key: String,
  val displayName: String,
  val lastKind: BlockKind,
  val lastSetMode: SetMode = SetMode.NORMAL
)

/**
 * Slot-agnostic canonical exercise identity, cross-week latest lookup, and ranked exercise catalog.
 * Standard exercises link across Week A/B/Custom by canonical name; Quick KB (`kb_*`) and WOD
 * blocks remain isolated so metcon/KB loads never overwrite heavy Strength baselines.
 */
object ExerciseCatalog {

  private val MULTI_SPACE_REGEX = Regex("\\s+")

  internal fun isQuickIsolatedItemId(id: String): Boolean =
    id.startsWith("kb_") || id.startsWith("quick_")

  fun canonicalExerciseKey(name: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return ""
    return trimmed.replace(MULTI_SPACE_REGEX, " ").lowercase(Locale.US)
  }

  fun resolveLatestEntry(
    itemId: String,
    exerciseName: String,
    kind: BlockKind,
    state: PersistedAppState
  ): LoggedEntry? = resolveLatestEntry(
    itemId = itemId,
    exerciseName = exerciseName,
    kind = kind,
    sessions = state.sessions,
    seedBaselines = state.seedBaselines,
    latestByItem = state.latestByItem
  )

  fun resolveLatestEntry(
    itemId: String,
    exerciseName: String,
    kind: BlockKind,
    sessions: List<WorkoutSession>,
    seedBaselines: Map<String, LoggedEntry>,
    latestByItem: Map<String, LoggedEntry>
  ): LoggedEntry? {
    val cleanId = itemId.trim()
    if (isQuickIsolatedItemId(cleanId)) return latestByItem[cleanId]

    val targetKey = canonicalExerciseKey(exerciseName)
    val orderedSessions = sessions.sortedWith(
      compareByDescending<WorkoutSession> { it.completedAtEpochMs }.thenByDescending { it.dateIso }
    )

    if (kind == BlockKind.WOD) {
      orderedSessions.forEach { session ->
        session.entries.lastOrNull { entry ->
          entry.kind == BlockKind.WOD && matchesIdOrKey(entry, cleanId, targetKey)
        }?.let { return it }
      }
      seedBaselines[cleanId]?.takeIf { it.kind == BlockKind.WOD }?.let { return it }
      latestByItem[cleanId]?.takeIf { it.kind == BlockKind.WOD }?.let { return it }
      if (targetKey.isNotEmpty()) {
        latestByItem.values.firstOrNull {
          it.kind == BlockKind.WOD && canonicalExerciseKey(it.exerciseName) == targetKey
        }?.let { return it }
      }
      return null
    }

    orderedSessions.forEach { session ->
      session.entries.lastOrNull { entry ->
        !isQuickIsolatedItemId(entry.itemId) &&
          entry.kind != BlockKind.WOD &&
          matchesStandardEntry(entry, cleanId, targetKey)
      }?.let { return it }
    }

    findStandardInMap(seedBaselines, cleanId, targetKey)?.let { return it }
    if (sessions.isEmpty()) {
      findStandardInMap(latestByItem, cleanId, targetKey)?.let { return it }
    }
    return null
  }

  private fun matchesIdOrKey(entry: LoggedEntry, cleanId: String, targetKey: String): Boolean {
    if (cleanId.isNotEmpty() && entry.itemId == cleanId) return true
    return targetKey.isNotEmpty() && canonicalExerciseKey(entry.exerciseName) == targetKey
  }

  private fun matchesStandardEntry(entry: LoggedEntry, cleanId: String, targetKey: String): Boolean {
    if (targetKey.isNotEmpty()) return canonicalExerciseKey(entry.exerciseName) == targetKey
    return cleanId.isNotEmpty() && entry.itemId == cleanId
  }

  private fun findStandardInMap(
    map: Map<String, LoggedEntry>,
    cleanId: String,
    targetKey: String
  ): LoggedEntry? {
    val direct = if (cleanId.isNotEmpty()) map[cleanId] else null
    if (direct != null && !isQuickIsolatedItemId(direct.itemId) && direct.kind != BlockKind.WOD) {
      if (targetKey.isEmpty() || canonicalExerciseKey(direct.exerciseName) == targetKey) {
        return direct
      }
    }
    if (targetKey.isEmpty()) return null
    return map.values.firstOrNull { entry ->
      !isQuickIsolatedItemId(entry.itemId) &&
        entry.kind != BlockKind.WOD &&
        canonicalExerciseKey(entry.exerciseName) == targetKey
    }
  }

  fun buildCatalog(
    state: PersistedAppState,
    activeDrafts: List<DraftEntryInput> = emptyList()
  ): List<CatalogExercise> {
    val seen = LinkedHashMap<String, CatalogExercise>()
    val remaining = LinkedHashMap<String, CatalogExercise>()

    fun upsert(
      target: LinkedHashMap<String, CatalogExercise>,
      name: String,
      kind: BlockKind,
      setMode: SetMode = SetMode.NORMAL,
      upgradeFrom: LinkedHashMap<String, CatalogExercise>? = null
    ) {
      val trimmed = name.trim()
      val key = canonicalExerciseKey(trimmed)
      if (key.isEmpty()) return
      val prior = upgradeFrom?.get(key)
      if (prior != null) {
        if (prior.lastKind == BlockKind.WOD && kind != BlockKind.WOD) {
          upgradeFrom[key] = prior.copy(lastKind = kind, lastSetMode = setMode)
        }
        return
      }
      val existing = target[key]
      if (existing == null) {
        target[key] = CatalogExercise(key = key, displayName = trimmed, lastKind = kind, lastSetMode = setMode)
      } else if (existing.lastKind == BlockKind.WOD && kind != BlockKind.WOD) {
        target[key] = existing.copy(lastKind = kind, lastSetMode = setMode)
      }
    }

    // 1. Active workout draft exercises first
    activeDrafts.forEach { draft ->
      upsert(seen, draft.exerciseName, draft.kind, draft.setMode)
      draft.wodConfig?.movements?.forEach { m -> upsert(seen, m.exerciseName, BlockKind.STRENGTH) }
    }

    // 2. Most recently logged in sessions
    state.sessions
      .sortedWith(compareByDescending<WorkoutSession> { it.completedAtEpochMs }.thenByDescending { it.dateIso })
      .forEach { session ->
        session.entries.forEach { entry ->
          upsert(seen, entry.exerciseName, entry.kind, entry.setMode ?: SetMode.NORMAL)
          entry.wodConfig?.movements?.forEach { m -> upsert(seen, m.exerciseName, BlockKind.STRENGTH) }
        }
      }

    // 3. Remaining template (active + archived) and seed baseline exercises alphabetically
    state.templates.values.forEach { tpl ->
      (tpl.items + tpl.archivedItems).forEach { item ->
        upsert(remaining, item.exerciseName, item.kind, item.defaultSetMode, upgradeFrom = seen)
        item.wodConfig?.movements?.forEach { m -> upsert(remaining, m.exerciseName, BlockKind.STRENGTH, upgradeFrom = seen) }
      }
    }
    state.seedBaselines.values.forEach { entry ->
      upsert(remaining, entry.exerciseName, entry.kind, entry.setMode ?: SetMode.NORMAL, upgradeFrom = seen)
    }

    return seen.values.toList() + remaining.values.sortedBy { it.displayName.lowercase(Locale.US) }
  }

  fun filterCatalog(catalog: List<CatalogExercise>, query: String): List<CatalogExercise> {
    val cleanQuery = canonicalExerciseKey(query)
    if (cleanQuery.isEmpty()) return catalog
    val startsWith = ArrayList<CatalogExercise>()
    val contains = ArrayList<CatalogExercise>()
    catalog.forEach { item ->
      when {
        item.key.startsWith(cleanQuery) -> startsWith += item
        item.key.contains(cleanQuery) -> contains += item
      }
    }
    return startsWith + contains
  }
}
