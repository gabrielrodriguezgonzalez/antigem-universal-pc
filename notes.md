# Project Notes & Deferred Fixes

## AntiGem Universal PC (Windows): chat OpenCode 1.0.7

- **Status:** Fixed in `pc-v1.0.7-phase4`, built in GitHub Actions.
- **Reported symptom (1.0.6):** OpenCode chat failed with every model on new conversations; server replied `Expected a string starting with "ses"`.
- **Root cause:** `DesktopOpenCode.newChat()` created temporary draft ids as `opencode-new-<uuid>` and `OpenCodeChatBackend.dispatchPrompt()` sent that id in `POST /session`. OpenCode only accepts session ids in its `ses_...` format.
- **Fix:** New desktop drafts use `OpenCodeChatBackend.newId("ses", descending = true)`. Existing drafts persisted by older versions (`opencode-new-...`) are migrated in `SessionJournal` before the session starts, preserving draft text, attachments and queue keys. 1.0.6's crash containment and `desktop.log` remain in place.
- **Deferred:** Keep an eye on `SessionJournal` validation when changing draft id formats; no test yet covers the OpenCode legacy-id migration.

## Termux:X11 (`ai.antigem.x11`): `BadParcelableException` — missing `CREATOR` on `ViewPager$SavedState`

- **Status:** Patched in the separate local `termux-x11/` checkout. The signed companion APK release is pending.
- **Reported symptom:** Crash reported via AntiGem's `CrashHandler` under `ai.antigem` during `ActivityThread.handleStartActivity` → `Activity.performRestoreInstanceState` → `Activity.onRestoreInstanceState` → `PhoneWindow.restoreHierarchyState`:
  ```text
  android.os.BadParcelableException: Parcelable protocol requires a Parcelable.Creator object called CREATOR on class androidx.viewpager.widget.ViewPager$SavedState
  Caused by: java.lang.NoSuchFieldException: CREATOR
  ```
  There is no AntiGem activity frame in the stack trace, and nothing new appears in `Last screens`.
- **Root cause:**
  - `antigem-termux-x11-sharedUid.apk` (`ai.antigem.x11`) declares both `android:sharedUserId="ai.antigem"` and `android:process="ai.antigem"` (see `app/src/main/java/ai/antigem/data/x11/X11DesktopManager.kt`), so its activities run inside AntiGem's process and uncaught exceptions hit AntiGem's `CrashHandler`. Because `CrashBreadcrumbs` is registered on `AntiGemApplication` (not Termux:X11's `com.termux.x11.LorieApp`), Termux:X11 screens never appear in `Last screens`.
  - The affected build's `com.termux.x11.MainActivity` uses `androidx.viewpager.widget.ViewPager` (`getTerminalToolbarViewPager()`) for its extra-keys toolbar and inherits `AppCompatActivity`'s state restoration.
  - R8 in `antigem-termux-x11-sharedUid.apk` stripped the static `CREATOR` field from `androidx.viewpager.widget.ViewPager$SavedState` — and from all 15 other `*SavedState` classes in that APK (`AbsSavedState`, `Toolbar$SavedState`, `SearchView$SavedState`, `AppCompatSpinner$SavedState`, `NestedScrollView$SavedState`, `RecyclerView$SavedState`, `LinearLayoutManager$SavedState`, `StaggeredGridLayoutManager$SavedState`, and all `androidx.preference.*SavedState` classes).
  - AntiGem's own `app/proguard-rules.pro` and `SafeActivity` / `SafeComponentActivity` guards only affect AntiGem's APK (which does not package `androidx.viewpager`).
- **Fix:** `lorie-app/proguard-rules.pro` keeps `Parcelable.CREATOR` fields in the companion APK. `MainActivity` and `LoriePreferences` catch `BadParcelableException` during view-state restoration and log the skipped state.
- **Release:** Ship the fix in a new signed `antigem-termux-x11-sharedUid.apk` from `antigem/termux-x11`.
