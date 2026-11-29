# Entregas for everything (phase 2 backlog F4)

Locator: `odd/tasks/deliveries-everything.md` · Engram mirror: `odd/deliveries-everything/tasks`
Branch: `feat/alert-actions` (published together with F1-F3)

## Objective

Any file the PC brings (txt, pdf, images, video, zip, apk...) lands in
Entregas with a "llegó algo nuevo" notice, works away from the home Wi-Fi
(the app already reaches the server through Tailscale), and opens on the
phone with the right app. Cloud (Drive / OneDrive) is a later, optional step.

## Current state (explored 2026-11-27 23:55)

- Server: `idupi-server/lib/delivery-registry.mjs` refuses non-`.apk`
  (`NOT_APK`), stores `<id>.apk`; `delivery-routes.mjs` always serves
  `application/vnd.android.package-archive`; CLI `bin/idupi-push.mjs <file.apk>`.
- App: `DeliveryInfo(id, name, size, sha256, sourcePath, createdAt)`,
  `DeliveriesViewModel` only installs (PackageInstaller session with SHA-256
  check), `DeliveryWatcher` + `DeliveryNotifications` notify new deliveries.

## Contract

- Registry entries gain `kind` (`apk` | `file`, missing = `apk` for old
  entries), `mimeType` (from the extension; `application/octet-stream`
  fallback) and keep `name`, `size`, `sha256`. Files are stored as
  `<id>.<ext>` (ext sanitized `[a-z0-9]{1,10}`, else no ext); old `<id>.apk`
  entries keep working. Any regular file up to 4 GiB; directories refused.
- Download route serves the entry's `mimeType` and `Content-Disposition`
  with the original name (existing Latin-1 safe naming kept).
- CLI: `idupi-push <file>` accepts any file (`--name <shown name>` optional);
  help text updated. `ls` shows kind.
- App: APK rows keep "Instalar". File rows: "Guardar" downloads (streamed,
  SHA-256 verified) into MediaStore `Download/IDUPI/<name>` (API 29+, unique
  name on collision), then "Abrir" (ACTION_VIEW with the content Uri, mime,
  read grant; chooser when no default) and "Compartir". Saved state survives
  app restarts (deliveryId -> content Uri, verified to still exist). The new
  delivery notice says "Llegó algo nuevo: <name>" and its tap opens Entregas;
  for a file the notice offers "Guardar y abrir".
- Neutral Spanish UI copy (tú).

## Tasks

- [x] T1 Server: registry kind/mimeType/ext storage, route mime + name, CLI
      any file, docs. Tests (touched files only; full suite has a known hang).
- [x] T2 App: DeliveryInfo kind/mimeType, MediaStore save + open + share,
      saved-state store, row actions, notice copy/action. Tests.
- [ ] T3 Live: push a PDF and a video from the PC at home and through
      Tailscale away from home; both arrive, save and open. PDF at home ok
      (owner 00:12: "me llegó el pdf, lo descargué y abrí"); video and
      off-LAN pending (owner: review in detail tomorrow).
- [ ] T4 Cloud bridge (later, needs owner decision): Drive / OneDrive upload
      of a delivery from the PC (existing connectors), link in Entregas.

## Checks

- App: `./gradlew :app:testDebugUnitTest :app:assembleRelease`.
- Server: `node --test` on touched test files.

## Progress / evidence

| Task | Commit | Checks |
|------|--------|--------|
| T1 | 8e7102d | work-2 (staged, its commit step failed; parent reviewed: stored name must match `<id>[.ext]`, legacy rows read as apk) — any file up to 4 GiB, kind/mimeType, `<id>.<ext>`, route mime, CLI any file + `--name`, `ls` kind. Delivery tests 29 ok. |
| T2 | a108c0a | work-1 — MediaStore `Download/IDUPI/` save with SHA-256 check, saved-state store, Guardar/Abrir/Compartir rows, "Llegó algo nuevo" notice with "Guardar y abrir" (background receiver, "Listo" follow-up). App 1757 ok. 1.89-entregas-todo (versionCode 90) installed by adb 00:07; server restarted; test PDF `dlv-342c0f525ce2` pushed. |
