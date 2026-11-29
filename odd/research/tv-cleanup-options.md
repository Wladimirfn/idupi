# TV cleanup options (consult-1, 2026-11-28; advisor rule)

For `odd/tasks/home-control.md` T6/T7. V = verified in source; R =
community-reported on some firmware; A = unverified on the owner's TVs.
Nothing was run on the TVs. Options are ranked, never dropped for being
unofficial (owner rule).

## Projects

| Project | What / how | License, risk, revert |
|---|---|---|
| Razdva122/clean-your-tv-lg-webos | Python; LG replacement Home (app grid/dock), optional debloat, update blocking; no-root edition = Developer Mode + on-TV helper; root edition = SSH | MIT; medium/high; `cytv restore` / `cytv uninstall` |
| IrvingGuerra/lglow | QML rooted replacement of LG Home (tested webOS 4.5), bind mounts, ad-domain blocking, Luna settings (promotions, watched list, preload) | MIT + LG caveat; high on webOS 5-6; `./instalar.sh TV_IP --quitar` |
| Ansub/tv-detox | Android/Google TV custom launcher + adb package disabling | MIT; medium/high (Chromecast boot loops when stock Home is disabled); `sh undo.sh TV_IP` |
| Gathin23/cleanyourtv | adb tools + per-model package lists, records recovery info | MIT; medium; its restore workflow |
| simbasjungles/free-my-tv | TV-side launcher, screensaver/package changes | MIT; medium/high; in-app restore |
| man15h/tellyscope | Kotlin phone-to-TV adb manager with disable history/undo | GPL-3.0 (do not copy code); medium |
| AadhithyaKC/tcl-androidtv-optimizer | TCL-specific PowerShell | MIT; high for Chromecast |

## LG webOS (UM7500PSB, SSAP paired)

Granted permissions are only known from responses: handle 401/404 and
`returnValue:false`.

Ads / promotions:
- A (medium, end-to-end if authorized): read then write over SSAP.
  `ssap://settings/getSystemSettings` `{"category":"general","keys":["homePromotion","screenSaverAd","adCookie"]}`;
  `ssap://settings/setSystemSettings` `{"category":"general","settings":{"homePromotion":"off"}}`.
  Revert = write the exact recorded prior value; read back after writes.
- B (medium/high, no dev mode/root if the alert permission works): the
  notification -> Luna route used by aiopylgtv / bscpylgtv:
  `ssap://system.notifications/createAlert`
  `{"message":" ","buttons":[{"label":"","onClick":"luna://com.webos.settingsservice/setSystemSettings","params":{...}}],"onclose":{"uri":"luna://com.webos.settingsservice/setSystemSettings","params":{...}}}`
  then `ssap://system.notifications/closeAlert` `{"alertId":"<returned>"}`.
  The close response does not report the Luna result: read back; restrict to
  owner-selected settingsservice keys, never arbitrary Luna URIs.
- C (medium): clean-your-tv no-root replacement Home (Developer Mode + Key
  Server on the TV, its installer); changes the launcher, not every ad.

Live Plus / ACR / telemetry:
- A (low, guided): Settings > All Settings > General > Live Plus off; review
  About This TV > User Agreements and Home Settings (labels vary).
- B (medium/high): `{"category":"option","settings":{"livePlus":"off"}}`
  (also R: `option.watchedListCollection`, `option.dbgLogUpload`,
  `option.faultLogUpload`) through A or B above; verify each key and after a
  reboot; consent may be rebuilt from agreements.
- C (high): root (check cani.rootmy.tv) + `luna-send` / hosts blocking (lglow
  script); not reachable from SSAP alone.

Updates: `ssap://com.webos.service.update/getCurrentSWInformation` `{}`
(may need READ_UPDATE_INFO); guided fallback Settings > General > About This
TV > Check for Updates.

## Google TV (GoogleTV0657)

One-time: Settings > System > About > Android TV OS build (tap 7x) >
Developer options > Wireless debugging > Pair device with pairing code
(IP, pairing port, code) then the connect port; or Network debugging 5555 +
RSA prompt. libadb TLS pairing support must be confirmed against the TV.

- Ads: 1) Apps only mode (low, guided; sponsored content stays; no Search /
  Assistant). 2) selective `pm disable-user --user 0 PKG` with a snapshot of
  `pm list packages -d --user 0` (candidates are diagnostics, not proven ad
  sources: com.google.android.feedback, com.google.android.tv.remotecontrol.logging).
  3) alternative launcher (tv-detox / free-my-tv), high: disabling
  launcherx caused Chromecast boot loops; setupwraith affects Cast/Wi-Fi.
- Telemetry: same snapshot / disable / enable workflow.
- Optimize: `pm trim-caches 999G`; `am force-stop PKG` on request; animation
  scales only with saved originals (`settings get/put global ...`).
- Updates: getprop build/security patch (installed, not availability);
  `cmd package resolve-activity --brief -a android.settings.SYSTEM_UPDATE_SETTINGS`
  then `am start -a android.settings.SYSTEM_UPDATE_SETTINGS`; guided fallback.
