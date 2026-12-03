# Feature: android-client-and-notes
Objective: implement Slices 3–6 of `docs/superpowers/specs/2026-12-01-character-chat-android-migration-design.md` directly from spec for the non-commercial meetup app `rag-client` (`com.meetup.ragclient`).
Branch: `feat/android-client-and-notes`. Runners: `npm run test:deno`, `npm run test:scripts`, `cd android && ./gradlew testDebugUnitTest assembleDebug`.

## Specs
- S1: Slice 5 Notes backend (`post-notes` with `pacing.ts`, `quality.ts`, `world.ts`; `note-responses` with `triage.ts`; cron migration `20261203000100_notes_cron.sql`; Deno tests; `README.md` Vault/cron docs) — AC5, V8, V9, A2, C13, R17.
- S2: Slice 3 Android foundation, Gradle project (`android/`, `com.meetup.ragclient`, `minSdk 26`), pure logic + all AC13 JUnit suites (`ChatSegments`, `EmojiMessage`, `ChatRows`, `ChatTurnCompleted`, `NoteReactions`, `ConversationTime`, `RecentConversationsFreshness`, `SseParser`), domain models, and data layer (`AuthRepository`, `ChatRepository`, `SseChatClient`, `ChatImageRepository`, `NotesRepository`, `ThemePreferencesRepository`).
- S3: Slice 3 & 4 & 6 Chat UI (`ChatTheme` light/dark crossfade, `ChatScreen`, streaming segments, mood header, typing indicator, day stamp, seen mark, `imePadding` V13, image attachment picker/preview/error AC8, retry idempotency V1/AC9, long-press `ReportReplySheet` AC12b, `ChatHaptics`, `ChatViewModelTest`).
- S4: Slice 3, 4, 5, 6 Home, Auth, Notes & Account UI (`SignInScreen`, `ChatsScreen` with swipe-delete + unread + `CharacterPickerSheet`, `NotesRow` + `CharacterNoteSheet` + `MyNoteComposerSheet` + `MyNoteViewerSheet` AC11, `AccountScreen` with sign-out + delete-account AC12, `ChatsViewModelTest`).
- S5: Integration, navigation wiring, meetup legal docs (`docs/legal/privacy-policy.md`, `docs/legal/terms.md`), root `README.md` Android section, `.gitignore` Android entries, full Gradle build & test verification (`./gradlew testDebugUnitTest assembleDebug`).
- S6: Independent verification of high-risk Notes backend (Slice 5) and full Android client/contract audit.

## Tasks
| ID | Spec | Owner / Route | Status | Commit |
|---|---|---|---|---|
| T1 | S1 | `notes-backend` (swarm `share`) | done | `566612f` |
| T2 | S2 | `android-core` (swarm `share`) | done | `a456227` |
| T3 | S1, S6 | `backend-verifier` (swarm `inherit`) | done | `566612f` verified |
| T4 | S3 | `android-chat-ui` (swarm `share`) | done | `8bfbaf0e` |
| T5 | S4 | `android-home-ui` (swarm `share`) | done | `39fc273a` |
| T6 | S5 | `android-integrator` (swarm `share`) | done | `e92145c` |
| T7 | S6 | `android-verifier` (swarm `inherit`) | done | `d822639` verified |

## Log
- L1 (2026-12-03): User requests verbatim:
  - "/swarm proceed implementation for @docs/superpowers/specs/2026-12-01-character-chat-android-migration-design.md if something is not clear ask first"
  - "directly from spec"
  - "rag-client is for a meetup so is not comercial app"
- L2 (2026-12-03): Implemented Slices 3–6 on `feat/android-client-and-notes` cleanly from spec (no secrets committed; `android/local.properties` holds meetup env values). Independent verification cleared Slice 5 backend (`566612f`, `#12`) and full Android client + blocker fix `d822639` (`#20`, `#24`). Observed results: `cd android && ./gradlew testDebugUnitTest assembleDebug` -> `BUILD SUCCESSFUL` (13 suites, 61 tests passed, 0 failed); `npm run test:deno` -> 87 passed, 0 failed; `npm run test:scripts` -> 19 passed, 0 failed; `npm run test:sql` (local Supabase DB) -> all 11 `*-check.sql` suites passed. Live device/emulator E2E (V13 keyboard / OAuth) and remote Supabase bootstrap/deploy (O1–O3) remain pending operator credentials and device.
