# Phone agent models and detected agents

## Objective
On the phone's agent settings, picking a terminal agent shows that agent's real models, and the agent list reflects the CLIs actually installed on the PC (including Kimi Code and MiniMax Code).

## Problem (owner report 2026-12-06)
- Phone > Agentes: for OpenCode, Gemini, Qwen, Pi and Command Code the provider choice is wrong (Gemini/Qwen/cmdc show only Anthropic); Pi shows providers, OpenCode does not.
- Server is correct (verified live): `/api/v1/agent-catalog` and `/api/v1/app-settings` carry per-agent providers/models (gemini: google, 11 models; opencode: 14 providers, 634 models; bindings per agent present).
- So the defect is in the phone's selection/fallback logic (`AgentSettingsSection.kt`, `AgentCatalog.kt`, `AppSettingsSync.kt`, `MainViewModel.usesAgentBindings`).
- Owner proposal: drop the provider step, show only models; the model id already carries the provider.
- Installed CLIs not in the catalog: `kimi` (Kimi Code, `~/.kimi-code/bin/kimi.exe`, config `~/.kimi/`), `mcode` (MiniMax Code, npm `@minimax-ai/code`).

## Decision
- One model picker per agent: models of providers with an active key, grouped under provider headers, with search. Selecting a model sets the binding's provider from `model.provider`. No separate provider chips.

## Scope
- Server: catalog adapters for kimi and mcode; agent list marks not-installed agents unavailable.
- Phone: fix the wrong-agent catalog, replace provider chips + model sheet with the grouped model picker.

## Constraints
- Never log keys, model choices, paths or user words; outcome kinds and counts only.
- UI copy neutral Spanish; code/comments/commits English; no AI attribution.
- Workers run targeted tests only; parent runs the full suites, builds the APK and installs.

## Tasks
- [x] M1 (work-3 95e5d77, 5a32fef, aec5ef9; merge 01efab8; targeted 61/61) kimi adapter reads ~/.kimi-code/config.toml, mcode reads ~/.minimax/config.yaml (+ mcode login store), keyActive presence only; launch entries; not_installed status. Live smoke: kimi 15 models, mcode 45. Worker log checked: only test placeholders, no real key.
- [x] M2 (work-1 a5d5102, fdfed52; merge 5725ab4) Root cause: picker fell back to `agent.agent` (turn runner = claude for gemini/qwen/cmdc/pi) when the entry was missing/unsupported, and returned empty entries verbatim. New `agentPickerCatalog`, `groupedProviderModels`, `bindingPatchForModel`; provider chips removed; RED 2 failures then GREEN; compileDebugKotlin ok.
- [x] M3 (parent) Merged; full suite 1667: 1665 pass, 1 screen-routes-auth flake during the restart (passes alone 2/2); server restarted with 0 terminals: 9 agents live (kimi 15 models, mcode 45); APK 2.47 in /sdcard/Download. Phone-side visual check pending the owner's install.

## Acceptance
- Gemini shows its 11 Google models; OpenCode shows its models grouped by provider; Pi, Qwen, cmdc show their own models.
- Kimi Code and MiniMax Code appear as terminal agents with their models.
- Choosing a model persists the right provider+model binding for that agent.

## Progress
- 2026-12-06 21:20: created; TDD off (no project config), ordinary checks; delivery ask-on-risk.
- 2026-12-06 21:42: M1+M2 merged; version 2.47 (7321b29); assembleRelease ok, APK pushed to /sdcard/Download/IDUPI-2.47.apk. Suite + restart pending.
- 2026-12-06 22:00: M3 done; waiting for the owner to install 2.47.
