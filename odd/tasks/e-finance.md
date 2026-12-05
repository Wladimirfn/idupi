# Finance ledger from bank notifications (Finanzas)

Locator: `odd/tasks/e-finance.md` · Engram mirror: `odd/e-finance/tasks`
Branch: `feat/idupi-e-finance` · Test runner: `:app:testDebugUnitTest` via the build lock

## Specs

### S1 — Pure `FinanceNotificationParser` (JVM-tested)
From a captured notification (`packageName`, `title`, `text`, `postedAtMillis`) recognize
Chilean bank/fintech transaction messages and extract `kind` (`INCOME` / `EXPENSE` /
`TRANSFER_IN` / `TRANSFER_OUT` / `CARD_PURCHASE`), amount in CLP (parse `"$1.234.567"`,
`"CLP 12.990"`, `"$ 5.000"`), merchant/counterparty when present, last-4 card digits when
present (keep only last 4), timestamp. Package-name allowlist + text patterns; unknown
packages ignored. Cover at least: Banco Falabella, BancoEstado, Banco de Chile, Santander,
BCI, Scotiabank, Mercado Pago, Tenpo, MACH. Promotions (`"aprovecha"`, `"oferta"`, credit
offers) are NOT transactions (reuse `InboxPromotionPolicy` signals). Realistic Spanish
fixtures; generic patterns (verb + amount) where exact bank wording is uncertain.

### S2 — Capture hook
When the inbox listener captures a notification from an allowlisted finance package, run the
parser and store the transaction locally on the phone (finance ledger file in app-private
storage). Deduplicate by package + amount + timestamp window (2 min). Existing inbox
behaviour unchanged.

### S3 — Categories
Deterministic merchant → category mapping: supermercado, transporte, comida, suscripciones,
IA y software (e.g. Anthropic, OpenAI, Claude, ChatGPT, Cursor, GitHub), salud, hogar, otros.
Editable by the owner per merchant ("Siempre clasificar X como …").

### S4 — UI
New "Finanzas" screen reachable from the main navigation where secondary screens live.
Shows month selector, income / expenses / balance, expenses by category (simple bars using
theme tokens), transaction list with edit (category, amount correction, delete), and manual
add.

### S5 — Insights (pure, JVM-tested `FinanceInsightsPolicy`)
Monthly salary detection (largest recurring monthly income), share of each category vs
income ("Tu gasto en IA y software equivale al 70 % de tu sueldo este mes"), month-over-month
change per category, unusual expense (> 2× category median). Show the top 3.

### S6 — Settings
"Finanzas desde notificaciones" switch, default OFF (sensitive). List of finance apps
detected with per-app toggle.

### S7 — Diet link
Small pure interface `FinanceHealthLinkPolicy` that can say e.g. "gastaste X en comida
rápida esta semana" from the comida category; wiring into Salud happens later.

### Privacy
Never log amounts, merchants, card digits or texts — logs carry kinds and counts only.
Ledger stays on the phone; nothing is sent to the PC.

### Tests
Parser fixtures per bank (income, purchase, transfer, promotion rejected), amount parsing
edge cases, dedup, categories, insights, persistence round-trip + legacy/empty load.

## Tasks

- [x] T1 Parse bank notifications into transactions — S1 (`data/finance/`, tests) · ef0d92f
- [x] T2 Ledger persistence, dedup, categories, insights, diet link — S2/S3/S5/S7 (tests) · b507c3e
- [x] T3 Hook capture into the inbox listener — S2 · e9fbe0a
- [x] T4 Finanzas screen, navigation and settings section — S4/S6 · 7a14c82

## Log

- L1 (2026-12-05, verbatim): "Read C:/Users/elmas/.claude/jobs/b9e3df15/tmp/common-rules.md and C:/Users/elmas/.claude/jobs/b9e3df15/tmp/e-task.md, then implement task E1 (finance ledger from bank notifications) completely in the worktree C:/Users/elmas/AndroidStudioProjects/IDUPI-worktrees/e-finance. Use ONLY the build-lock script for Gradle. Report commits, files, observed verification and decisions."
- Decisions: models/policies live in `data/finance` (mirrors `data/health`); `FinanceSettings`
  in `domain/model` for the settings repository; ledger is an app-private JSON file
  (`finance-ledger.json`) like the inbox retry queue; merchant category overrides persist in
  the same file; UI copy neutral Spanish (tú).
- Decisions (parser): package allowlist plus vendor prefixes (`cl.bancofalabella.`, …) because
  bank apps publish edition variants; exact package names are also declared in the manifest
  `<queries>` for installed detection. Generic verb + amount patterns, never a bank-specific
  template. Promotions win unless the text carries a completed past-tense signal. Amounts
  outside 1..999.999.999 are rejected; cents truncate.
- Decisions (ledger): dedupe key = package + amount + ±120 s; manual entries are never deduped.
  Income/expense totals exclude transfers (an internal move is not spending); card purchases
  count as expenses. Insights order: share of salary, unusual (>2× category median), then
  month-over-month change; salary history looks back 6 months.
- Verified (2026-12-05): `:app:testDebugUnitTest` via the build lock — 365 suites, 3,222
  tests, 0 failures, 0 errors, 0 skipped.
