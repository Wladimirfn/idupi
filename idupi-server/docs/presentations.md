# Presentations from phone images (F1)

The owner asks the agent "arma una presentación con las imágenes que me llegaron
por WhatsApp usando la plantilla `<nombre>`". The PC builds a `.pptx` and
delivers it to the phone through Entregas (the same delivery list as APKs and
files).

## Flow

1. `idupi-phone media list --app whatsapp --since 1440 --limit 30`
   (or `--app camera`, `--app all`) prints `id, size, takenAt, name`, newest
   first. The filesystem has no chat name, so neither the list nor the agent
   invents one.
2. `idupi-phone media pull <id...>` uploads the chosen images to
   `/api/v1/phone/media/upload`; each file is stored under
   `idupi-server/data/media/<phc-command-id>/` and the command result carries
   the local PC paths.
3. `idupi-desk present --template <name> --title "<t>" [--subtitle "<s>"] \
   --images <paths...> [--notes]` builds the deck from the owner's template
   (title slide + one slide per image, fitted, aspect preserved) inside the
   desk workspace and registers it as a delivery.
4. The phone opens Entregas and the presentation is there like any other
   delivered file. The CLI prints the delivery id (`dlv-…`).

The phone bubble agent can run steps 1 and 2 (its one tool is `idupi-phone`);
the IDUPI Desk profile runs all four (`idupi-desk present` is pre-approved, no
approval card). Both prompts describe the flow.

## Phone side

- `media list` reads `MediaStore` images filtered by `RELATIVE_PATH`:
  `Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images` and
  `Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business
  Images`, plus `DCIM/Camera` for the camera roll.
- Android 13+ needs `READ_MEDIA_IMAGES`; older releases use
  `READ_EXTERNAL_STORAGE`. Ajustes > Asistente del teléfono > "Fotos para
  presentaciones" asks for it. Without the grant both actions fail with
  `Dale a IDUPI permiso de fotos`, which the agent relays.
- Reading media is a read: `phone-risk.mjs` classifies `media` free, so no
  approval card. Logs keep counts only (never names, titles or paths).
- 20 MiB per image, 40 images per request (server), 30 ids per pull (contract).

## Templates

Templates live in `idupi-server/data/presentation-templates/<name>.pptx`
(gitignored). The owner drops their own files there; lookup ignores case,
accents, spaces and punctuation (`corporativa 2026` = `Corporativa-2026`).

When `idupi.pptx` is missing the server generates a neutral 16:9 template named
**idupi** with the builder script, so the flow works on a fresh install.

## Runtime requirement

The builder uses [python-pptx](https://python-pptx.readthedocs.io/), because
`pptxgenjs` cannot read an existing `.pptx` template and reusing the owner's
layouts/theme is the requirement. The server itself keeps zero npm
dependencies.

```powershell
python -m pip install --user -r idupi-server/scripts/requirements-presentations.txt
```

Set `IDUPI_PYTHON` to a specific interpreter if `python` is not on `PATH`.
Without python-pptx, `present` answers a clear error and the rest of IDUPI
keeps working; `node --test` skips the builder test with that message.

## Routes

| Method | Path | Purpose |
|--------|------|---------|
| POST | `/api/v1/phone/media/upload?request=<phc-id>&name=<file>` | Raw image body; 20 MiB and 40-file caps; sanitized name; answers `{ media: { name, size, path } }` |
| POST | `/api/v1/desk/presentations` | `{ template, title, subtitle?, images: [absolute paths], notes? }`; answers `201 { delivery, slides, template }` or `400` with `templates` when the name is unknown |

Both are behind the bearer token like every other API route. Titles, file
names and paths never reach the server log; only counts and ids do.

## Tests

```powershell
node --test idupi-server/test/phone-media.test.mjs
node --test idupi-server/test/presentation.test.mjs
node --test idupi-server/test/idupi-phone-cli.test.mjs
node --test idupi-server/test/idupi-desk-cli.test.mjs
```

The builder test needs python-pptx; without it the test reports a skip.
