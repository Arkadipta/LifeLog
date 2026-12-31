# ADH — Ad-hoc tasks

Small, self-contained requests that arrive during the release and belong to none of the three
features. This file is the place to put them so they never disturb the CF / ARC / AGG
numbering.

## How to add one

1. Take the next free id (`ADH-02`, `ADH-03`, …). Ids are never reused or renumbered.
2. Copy the template below, fill every heading (write "None" rather than deleting one).
3. Add a row to the index in [README.md](README.md) §3.
4. If the task turns out to need a schema change, it takes `SCHEMA_VERSION + 1` like any other
   spec and follows the rules in `data/db/Migrations.kt` (FND-01).
5. If it grows past one session or starts to depend on feature specs in both directions, it is
   not ad hoc — promote it into the feature file it belongs to.

### Template

```markdown
## ADH-NN — <short, unambiguous title>

### 1. Objective
### 2. Current implementation      (files, functions, line refs as of the commit you read)
### 3. Required behaviour          (exact behaviour, edge cases)
### 4. Technical design
### 5. Data model / persistence changes
### 6. UI/UX changes
### 7. Interactions with existing functionality
### 8. Testing requirements
### 9. Dependencies
### 10. Open questions / product decisions
### 11. Acceptance criteria
```

Paths are relative to `app/src/main/kotlin/com/lifelog/app/` unless they start with `app/`.

---

## ADH-01 — Event edits must not rewrite `createdAt` (targeted update)

*Found while inspecting the save path for ARC-01. Not requested; listed as decision P-15.*

### 1. Objective
Editing an event must change only what the editor edits. Today it also rewrites the event's
creation timestamp, and the same mechanism would silently wipe any column added to
`event_types` later (ARC-01's `archivedAt`).

### 2. Current implementation
- `ui/events/CreateEventViewModel.persist` (:207–225) builds
  `EventType(id = existingId, name, description, category, colorArgb, iconName, fields)` —
  `createdAt` is not passed, so it takes the data-class default `System.currentTimeMillis()`
  (`domain/model/EventType.kt:11`).
- `data/repository/EventRepository.saveEventType` (:97–111), for an existing id, calls
  `eventTypeDao.update(eventType.copy(updatedAt = now).toEntity())` — a full-row `@Update`
  (`data/db/dao/EventTypeDao.kt:38`), and `EventType.toEntity()` (`data/db/Mappers.kt:53`)
  copies `createdAt` across.
- Net effect: every edit sets `event_types.createdAt = now`.
  `EventFilterUseCase.sortEventTypes` (`domain/EventFilterUseCase.kt:67–68`) sorts
  `CREATED_NEWEST` / `CREATED_OLDEST` on that column, so an edited event jumps to "newest".
- Verified by reading the full path. Repro: create events A then B; sort *Newest created* →
  B, A; edit A's description and save → A, B.

### 3. Required behaviour
- Saving an existing event updates `name`, `description`, `category`, `colorArgb`, `iconName`
  and `updatedAt`, replaces the field set as today, and leaves every other column of the row
  untouched — `createdAt` now, and any column added later.
- Creating a new event is unchanged (`createdAt = updatedAt = now`).
- Edge cases: an edit that changes nothing still advances `updatedAt` (as today); the CSV
  wizard's event creation (`csv/CsvImportEngine.import`, :128) is an insert and is unaffected.

### 4. Technical design
- `EventTypeDao`: add
  ```kotlin
  @Query("""UPDATE event_types SET name = :name, description = :description,
            category = :category, colorArgb = :colorArgb, iconName = :iconName,
            updatedAt = :updatedAt WHERE id = :id""")
  suspend fun updateDetails(id: Long, name: String, description: String, category: String,
                            colorArgb: Int, iconName: String, updatedAt: Long)
  ```
- `EventRepository.saveEventType`: the `else` branch calls `updateDetails(…)` instead of
  `update(…)`. Stay inside the existing `db.withTransaction`.
- Delete `EventTypeDao.update` if it has no other caller (it has none at the baseline).
- Add one sentence to `saveEventType`'s KDoc: writes are targeted so they never touch columns
  the editor does not own.

### 5. Data model / persistence changes
None (no schema change). Existing rows whose `createdAt` was already rewritten by past edits
cannot be recovered and are left as they are.

### 6. UI/UX changes
None. The created-date sorts stop moving edited events.

### 7. Interactions with existing functionality
- `observeEventType` / `observeAllEventTypes` re-emit as before (`updatedAt` still changes).
- JSON export, SQLite backup: unaffected.
- ARC-01 relies on this: with a full-row update, editing an archived event would un-archive it.

### 8. Testing requirements
- Instrumented (in-memory Room, alongside `EventTypeFieldsQueryTest`):
  `saveEventType_edit_keepsCreatedAt_advancesUpdatedAt` — insert with a fixed old `createdAt`,
  edit through the repository, assert `createdAt` unchanged, `updatedAt` larger, name changed,
  field set replaced with ids preserved.
- Mutation check: restore the full-row update in place → the test fails.
- Emulator: the repro in §2 no longer reorders.

### 9. Dependencies
None. (ARC-01 depends on this.)

### 10. Open questions / product decisions
None. P-15 (is the fix wanted) was settled on 2026-12-31, when the owner asked for this spec.

### 11. Acceptance criteria
- [x] Editing an event leaves `createdAt` unchanged (test + emulator repro).
- [x] `saveEventType` no longer performs a full-row update of `event_types`.
- [x] New-event creation and field replacement behave as before; unit and instrumented suites green.

---

## ADH-02 — A failed or interrupted restore must not damage the live database

*Found while implementing FND-01; requested by the owner 2026-12-31.*

### 1. Objective
The step of a restore that swaps the files must leave the user with either the complete old
database or the complete new one, whatever fails and whenever the process dies.

### 2. Current implementation
As of `610a59c`, `SqliteRestore.applyStagedRestoreIfPresent` swaps by copying: live → rollback
file, delete the live sidecars, staged → live. Its error handler copies the rollback file back
over the live one. Three faults:
- **A truncated rollback replaces good data.** If the first copy fails half-way (a full disk),
  the live file is still whole — and the handler overwrites it with the partial copy.
- **The rollback is missing recent changes.** Only the main file is copied. Room runs in WAL
  mode and the restart ends the process without folding the log in, so the latest changes are
  often only in `lifelog.db-wal`, which is then deleted.
- **Dying mid-copy leaves a partial live file.** The next start copies that partial file over
  the rollback before trying again.

### 3. Required behaviour
- If the swap fails, the live database — main file and log — is exactly what it was, the staged
  file is discarded, and the user sees "The restore could not be completed. Your previous data
  was kept."
- If the process dies during the swap, the next start puts the live database back and tries the
  restore again; if the staged file has become unusable, the old data is still there.
- If putting the old database back fails too, nothing is deleted, and the next start tries again.
- A restore that succeeds behaves as before.
- Edge cases: no live database yet; the process dying while the old database is being put back;
  an empty live database created by Room in the meantime (replaced by the old one).

### 4. Technical design
- `export/DatabaseSwap.kt` (new; plain `java.io`/`java.nio`, JVM-testable). It copies nothing:
  the live database is renamed aside and the staged file renamed into its place. A rename is
  atomic and needs no free space, so no step can leave a partial file.
  - `replaceLive()`: logs aside, then the main file, then staged → live. The last rename
    consumes the staged file and is the commit point.
  - `settle()`: staged file still there → put the main file back, then the logs; staged file
    gone → delete the previous database. The error handler and the next start both call it, and
    it can be repeated after being interrupted.
  - The order of the renames is what lets `settle()` tell whose sidecars it is looking at.
- `applyStagedRestoreIfPresent` settles first, then validates, pre-opens (FND-01) and swaps.
- The set-aside file is `restore_previous.db`, not the old `restore_rollback.db`: a 1.0 build
  could leave a truncated file under the old name, and the new code trusts what it finds.

### 5. Data model / persistence changes
None.

### 6. UI/UX changes
None.

### 7. Interactions with existing functionality
- **FND-01**: the pre-open is unchanged and still runs before the swap; its §4.6 remark about
  the rollback copy is superseded by this spec.
- **Android backup**: `restore_previous.db` is in `filesDir`, which the backup rules leave out.
- `ImportEngine` (staging) and the restart are unchanged.

### 8. Testing requirements
- JVM `DatabaseSwapTest`: stop the swap before each rename, and the undo before each rename,
  with no log, a `-wal` and a `-journal`; the old database is complete afterwards.
- Instrumented `SqliteRestoreApplyTest`: with a change that exists only in the live WAL, a
  failed swap keeps it; an interrupted swap completes on the next start; an interrupted swap
  whose staged file became unusable is undone.
- Mutation checks: main file aside first; logs put back first; the log not kept; another
  database's sidecars kept; no settle at the start → each fails a test.
- Emulator: a normal restore, and one with the disk full.

### 9. Dependencies
FND-01.

### 10. Open questions / product decisions
None.

### 11. Acceptance criteria
- [x] No file is copied during the swap.
- [x] A swap stopped at any rename, and an undo stopped at any rename, ends with the complete old database.
- [x] Changes that exist only in the live WAL survive a failed swap.
- [x] An interrupted swap is completed or undone on the next start.
- [x] Unit and instrumented suites green.
