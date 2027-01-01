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

---

## ADH-03 — A full Timeline widget must still update

*Found on the emulator while verifying CF-04; requested by the owner 2027-01-02, as the next task.*

### 1. Objective
Every update of the Timeline widget must reach the home screen. Today, when the widget has many
rows, Android drops the update and the widget keeps showing old entries.

### 2. Current implementation
As of `3ac872a`; paths in `widget/TimelineWidget.kt`, Glance 1.1.0.
- The widget fetches up to `MAX_ENTRIES = 50` entries and puts all of them in a `LazyColumn`.
  Each row is meant to list every field of the entry and its whole note. *Corrected while
  implementing:* it did not. Glance draws at most ten children of a `Column` and drops the rest,
  so on an "All Events" widget an entry with ten fields showed six, and no note.
- `sizeMode` is `SizeMode.Responsive` with three sizes. Above API 31 (Android 12L and
  later) Glance puts the rows into the update itself, once per size, so each row travels three
  times. On older versions the launcher fetches the rows separately
  (`GlanceRemoteViewsService`), so this limit does not apply to them there.
- The layout depends on the size only through `isCompact = size.width < 220.dp`. The 220 × 180 and
  320 × 250 dp versions are therefore identical, and a third of the message is a duplicate.
- The system passes the update on to the launcher. If it is too large, `AppWidgetServiceImpl`
  logs a `TransactionTooLargeException` and the launcher never receives it. This happens in the
  system process: the app sees no error and cannot catch one. The widget stays as it was until
  the launcher loads it again.
- The comment on `MAX_ENTRIES` says 50 stays "well under" the limit. It does not.

Measured on an API 36 emulator, "All Events", short notes, launcher listening:

| Build | Entries | Number fields per entry | Update |
|---|---|---|---|
| before CF-04 | 30 | 2 | delivered |
| before CF-04 | 30 | 3 | dropped, 591 288 bytes |
| before CF-04 | 50 | 2 | dropped, 856 920 bytes |
| CF-04 | 30 | 2 and a formula | dropped, 587 208 bytes |
| CF-04 | 10 | 2 and a formula | delivered |

So the limit is below 587 208 bytes. That fits half of Android's 1 MB transaction buffer, the
share open to one-way calls, but the exact figure was not measured. CF-04 did not cause this; a
computed field adds a line to each row and so makes it more likely.

### 3. Required behaviour
- After an entry is added, edited or deleted, the widget shows the change, however many entries,
  fields and long notes there are.
- The widget shows the newest entries that fit, up to `MAX_ENTRIES`. No entry is skipped in
  between, and the newest one is always shown.
- "Show more in app" appears whenever the widget leaves out entries it fetched, as well as when
  the fetch reached `MAX_ENTRIES`.
- A very long note or text value is shortened with "…" in the widget. The app is unaffected.
- A widget whose entries all fit looks as it does today, at every size.
- Edge cases: no entries; one entry that is over the budget by itself; an event with very many
  fields; non-Latin text and emoji; all three scopes (all events, one event, one tag).

### 4. Technical design
1. **Drop the duplicate size.** Remove `DpSize(320.dp, 250.dp)` from `sizeMode`. Say in the
   comment that every size costs a full copy of the list, so a size belongs there only if the
   layout differs at it.
2. **Fit the rows to a budget.** Step 1 alone is not enough: two thirds of 856 920 is still about
   571 000 bytes. Add `domain/WidgetRowBudget.kt` (pure, no Android imports): given the entries
   and their fields, return how many of the newest fit. A row's estimated cost is a base, plus an
   amount per field line, plus its text in UTF-8 bytes, all times the number of sizes.
   Derive that number from the same list `sizeMode` uses, so the two cannot drift apart.
3. **Shorten long text** before both estimating and drawing, in one place.
4. **Calibrate by measuring.** Take the constants from real updates: write the composed
   `RemoteViews` to a `Parcel` and read `dataSize()`. Round up. Aim for at most 400 000 bytes,
   which leaves room for other messages sharing the buffer.
5. `atCapacity` becomes "some entries are not shown". Correct the comment on `MAX_ENTRIES`.

Considered and not chosen: a lower fixed `MAX_ENTRIES`, because rows differ too much in size, so a
safe number would be needlessly small for most events; and catching the error, which the app
never receives.

### 5. Data model / persistence changes
None.

### 6. UI/UX changes
A widget with many or large rows shows fewer of them, followed by the existing "Show more in app"
row. Long notes end in "…". Nothing else changes.

### 7. Interactions with existing functionality
- **CF-04**: computed values are ordinary field lines and count towards the budget.
- **CF-07** shortens how computed values are printed. It needs no change here.
- **API 31 and older** do not have the problem (§2). The budget applies there too, so that there
  is one behaviour to test.
- **`EventRepository`**: the queries and their limit are unchanged.
- The Quick Add widget has no list and is not affected.

### 8. Testing requirements
- JVM `WidgetRowBudgetTest`: everything fits; the cut keeps the newest without gaps; the first
  entry is kept even when over the budget; more fields or longer text means fewer rows; long text
  is shortened without splitting an emoji; no entries.
- Instrumented: compose the widget's content with 50 entries of two, three and ten fields, and
  with long notes, and assert that the real parcel stays under the target. Mutation checks: put
  the third size back without counting it, or ignore the budget → the test fails.
- Emulator, with the launcher running: the dropped cases of §2 now arrive, with no
  `TransactionTooLargeException` in the log. Then add an entry in the app and see it appear
  without restarting the launcher.
- Screenshots before and after, below 220 dp and above 320 dp wide, for a widget whose entries all
  fit: no visible difference.
- *For the emulator*: a freshly placed widget leaves the launcher in resize mode, where it shows
  old content whatever is sent. Restart the launcher once before testing.

### 9. Dependencies
None.

### 10. Open questions / product decisions
**P-30** — what a widget does when not everything fits. Default: fewer rows, each with all its
fields. Alternative: keep up to 50 rows, but show only the first few fields of each.

### 11. Acceptance criteria
- [x] The dropped cases of §2 are delivered with the launcher running.
- [x] The measured size stays under the target for every case in §8 (test).
- [x] The newest entries are shown without gaps, and "Show more in app" appears whenever some are left out.
- [x] A widget whose entries all fit looks the same as before, except that an entry with more
  fields than Glance drew (§2) now shows them, and its note.
- [x] Unit and instrumented suites green.

### 12. As built (2027-01-02)
- **The limit**, measured with the launcher running: 511 796 bytes arrives, 557 928 is dropped.
  Two updates of 396 756 bytes sent with no gap both arrive, so 400 000 stays the target.
- **One drop remains, and it is harmless.** While a new version of the app is being installed, the
  system sends the stored content of all widgets again. With two full widgets these were dropped
  at 356 576 and 375 852 bytes. The app then refreshes its widgets itself.
- **Every field is drawn.** P-30's "each with all its fields" needed this: the field lines now sit
  in nested groups of ten. One row shows at most 40 fields; beyond that, "Show more in app".
- **Texts are cut at 500 characters**, between whole characters. Together with the 40 fields, this
  keeps the largest possible row inside the target, so the newest entry always fits.
- **Android 12L gets half the budget.** Before Android 13 Glance builds rows from more parts, and
  the same row takes up to 1.7 times as much. Measured on API 31, which builds them the same way;
  there was no 12L image to test the delivery on.
- **Rows shown of 50**, short notes, two sizes: with two fields 30 on "All Events" and 43 on a
  single-event widget, whose rows do not name the event; with three fields, 26 and 36.
