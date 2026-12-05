# IDUPI notification filtering (B1-B5)

Branch: feat/idupi-b-notifications · Delivery: ask-on-risk · Tests: build-lock `:app:testDebugUnitTest`

## Specs

- S1: Filtered notifications leave the Android shade after IDUPI captures them. Never cancelled: ongoing / foreground services, calls, alarms, navigation, media, IDUPI's own notifications, system/security (verification codes) and any VIP source.
- S2: New owner switch "Ocultar de la barra lo que IDUPI filtra", default ON.
- S3: The bubble and Alertas present only notifications that pass the filter; promotions and silenced rules surface as Resúmenes / Promociones.
- S4: Rules by app package, by conversation (person or group key) and by type (promotion, social group, other). Actions: SILENCE (never alert, keep the digest) and VIP (always alert). Precedence: VIP > conversation > app > type.
- S5: Existing per-conversation silence data migrates to the new rule store; the per-message silence UI is replaced.
- S6: Deterministic Spanish promotion detection for commercial urgency/offers from non-person senders, combined with the AI classifier. "Consorcio: quedan 48 horas para contratar seguro de auto" is a promotion; a friend writing "quedan 2 horas para la junta" is not.
- S7: Owner-managed VIP list of apps and people ("Importantes para mí"). VIP always alerts and the classifier prompt receives the VIP names/apps as context. VIP still respects existing quiet rules.

## Tasks

- [x] T1 [S4,S5] Rule model, precedence and persistence (settings + DataStore) — inline — 7428359
- [x] T2 [S6] Promotion detector with positives/negatives — inline — 7428359
- [x] T3 [S1,S2] Shade decision policy + listener wiring + owner switch — inline — 871b521
- [x] T4 [S3,S7] Alert/bubble filtering, VIP selection, Alertas/UI management, server VIP prompt context — inline — 871b521, 94a925f, cc88ef6
- [x] T5 [all] Build-lock test run + release check — inline — bottom

## Log

- L1: "Read ... common-rules.md and ... b-task.md, then implement task B (notification filtering) completely in the worktree ... Use ONLY the build-lock script for Gradle. Report commits, files, observed verification and decisions."
- Decisions: promotion wins over VIP for alerting (a classified promotion never alerts, the owner's hard requirement); VIP protects from shade removal and from silence rules. Types offered: promotion, social group, other (the existing classifier exposes promotion + group flags).

- L2: Build lock `:app:testDebugUnitTest :app:assembleRelease` green: 3111 tests, 0 failures, 0 errors; app/build/outputs/apk/release/app-release.apk produced. Server `node --test idupi-server/test/inbox-agent.test.mjs idupi-server/test/inbox-routes.test.mjs`: 110 pass, 0 fail.
