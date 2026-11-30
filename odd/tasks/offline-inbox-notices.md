# Offline inbox notices
Isolated local worktree on baseline `d3ade14`; preserve the Android 2.10 source overlay. No commits or phone installation.
Verification: Android `:app:testDebugUnitTest`; device trial by the owner after delivery.

## Specs
- S1: “deveria mostrarme la notificaion y luego cuando esta listo el resumen se carga y queda como se muestra actual mente” — keep a local copy before server I/O; reconcile the same notice with server analysis.
- S2: “no quiero que llegen mas notificaciones ahi jamas nunca todo pasa por la la burbuja” — do not publish inbox duplicates; retain the original when the bubble cannot display the saved message, including the confirmed “es 1” choice.
- S3: “las notificaiones se deben ir clasificando segun su grado de importancia” — agent importance orders both surfaces; break ties by recency.
- S4: “descarta todo lo que esta en alertas” and “pon un basureito con el elstilo de la apps” — an icon beside refresh clears the main list; pending approvals remain separate and undecided; source messages stay untouched.
- S5: “luego que este listo, la quites completa una vez yo la instale en mi telefono y la pruebe” — keep the isolated copy through installation and trial; remove only after the owner confirms.

## Tasks
- [x] T1 S1–S3 — inline: durable capture, enrichment, importance, and shade routing. Risk: persistent local notices and concurrent capture/poll. Focused RED observed, final Android tests green.
- [x] T2 S4 — inline: clear current inbox with durable dismissal and separate approval access. Offline clear, stale refresh, and unchanged approvals explicitly tested.
- [x] T3 S5 — inline: signed APK `2.12 (113)` built, audited (`audit-3`), installed, and confirmed by owner; PR merged, `v2.12` release published, and temporary worktree retired.

## Log
- L1: “era solo eso, listo ya quedo , ahora bien algo que necesito que agreges en la apps en alerta un boton al lado del de actualizar para eliminar todas las notificaiones. lo otro algo importante que debemos ver por que sucede es que cuando me quedo sin internet el sistema de la brubuja o bien la apps en si no funciona , entiendo lo del agente, pero aun asi deberia aun llegar las notificaiones a la burbuja , por que idupi igual avaisa en las notificaiones de android mas la notificaion de la apps osea en la notificaion de andriod cuando no esa el agente activo me muestra 2 notificaiones iguales. cuando no deberia ser como he pedido varias veces yo no quiero que llegen mas notificaciones ahi jamas nunca todo pasa por la la burbuja y llega la burbuja y lo muesra la burbuja. ejemplo algo que debemos correguir es que la burbuja se activa al llegar una notificaion cuando tiene el resumen listo, cuando deberia ser al reves deveria mostrarme la notificaion y luego cuando esta listo el resumen se carga y queda como se muestra actual mente , lo otro dentro de la musma burbuja como en alaertas algo igual a correguir es que las notificaiones se deben ir clasificando segun su grado de importancia algo que ya hace el agente que le ponde cuales son las mas importantes . me explico bien, si gustas me puedes hacer preguntas”
- L2: “es 1, ojo con algo que dices lo de el boton junto  actualizar descarta los avisos de idupi, osea descarta todo lo que esta en alertas por que quizas ya se respondieron o la persona los quiere limpiar y ya”
- L3: “exacto debe vaciarce todo quedar limpio pero ojo no crees un boton que dida vacia alertas, pon un basureito con el elstilo de la apps o olgo bonito que identifique eso”
- L4: “porsupuesto, luego que este listo, la quites completa una vez yo la instale en mi telefono y la pruebe”
- L5: “puedes continuar”
- Created an isolated sibling worktree at `d3ade14`; verified the 23 copied Android/README source paths against the original. Incremental candidate changes remain uncommitted. Receipt-driven mode is off.
- Intermediate independent verification found four blockers: a temporary window when the bubble was disabled, stale rows after an offline close, reused Android keys with identical timestamps, and cold-start retries bypassing durable dismissals. All four were corrected and independently rechecked.
- Final `:app:testDebugUnitTest :app:assembleRelease`: 2,221 tests, zero failures or skips. `app/build/outputs/apk/release/app-release.apk` is `com.idupi.app` 2.11 (112), signed with the same certificate as the previous local release. SHA-256 `6217D7D728E63D55A42B6B37D77AD17265F1863FE5ED12183631A0962FBAD0F9`.
- Device trial is pending. Do not remove the worktree until the owner confirms installation and testing.
- L6: “osea instalame el apk nuevo para probar”
- Installed the checksum-verified signed APK in place on the previously paired Android phone. The package version changed from 2.10 (111) to 2.11 (112); no uninstall, data wipe, or settings change. Owner device trial remains pending.
- L7: Follow-up 2.12 (113) fixes for Samsung One UI quiet routing (`IMPORTANCE_MIN=1`, lock-stable `isBubbleRoutingActive`, `onCapturedPost`, `cancelOrphanedGroupSummary`), fly-out/collapse swipe dismiss + suggestion swipe-left reformulate (`POST /api/v1/inbox/reply/reformulate`), and conversation normalization/stacking (`InboxConversationNormalizer`, group stack analysis, richer server deduplication). Audited with `idu-pi` `audit-3` (`xiaomi/mimo-v2.6-pro`), all 3 audit findings fixed, `2,233/2,233` Android unit tests + `181/181` server inbox tests passing, signed APK SHA-256 `35C6AF20BE8A4012CBC43F867E981CE56D19AF7888179137EC2615BB29066A4D` verified on Samsung S24 Ultra and approved by owner for PR merge and `v2.12` GitHub release.
