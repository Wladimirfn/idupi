package main

import "fmt"

// offlineHTML is the friendly local page shown when the server is down or the
// token is rejected. It is fully self-contained: no network, no external
// assets, so it renders even when nothing is listening.
func offlineHTML(kind string, port int) string {
	title := "IDUPI no está corriendo"
	body := "Abre el servidor en tu PC y vuelve a intentar."
	hint := "En la carpeta idupi-server ejecuta: .\\scripts\\start-server.ps1"
	if kind == "unauthorized" {
		title = "El token no es válido"
		body = "Revisa el archivo .idupi-token en la raíz del repositorio y reinicia el servidor."
		hint = "El panel reintenta solo cuando el servidor vuelve."
	}
	const drop = `<svg class="drop" viewBox="0 0 24 24" aria-hidden="true"><path d="M12 2.2c0 0-6.6 7.4-6.6 12a6.6 6.6 0 1 0 13.2 0C18.6 9.6 12 2.2 12 2.2z"/></svg>`
	return fmt.Sprintf(`<!doctype html>
<html lang="es">
<head>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'">
<title>IDUPI Desk</title>
<style>
  :root { color-scheme: dark; }
  html, body { height: 100%%; margin: 0; }
  body {
    background: #090D16;
    color: #F8FAFC;
    font-family: "Segoe UI", system-ui, sans-serif;
    display: grid;
    place-items: center;
    user-select: none;
  }
  .card {
    width: min(360px, 82%%);
    text-align: center;
    padding: 40px 28px;
    border-radius: 20px;
    background: #121A2B;
    border: 1px solid #24324A;
    box-shadow: 0 24px 60px rgba(2, 6, 23, .55);
  }
  .drop { width: 64px; height: 64px; fill: #818CF8; filter: drop-shadow(0 6px 18px rgba(99, 102, 241, .45)); }
  h1 { font-size: 20px; font-weight: 600; margin: 18px 0 8px; letter-spacing: .2px; }
  p { color: #9BAAC0; font-size: 14px; line-height: 1.55; margin: 0 0 10px; }
  .hint { color: #64748B; font-size: 12px; margin-top: 6px; }
  button {
    margin-top: 22px;
    border: 0;
    border-radius: 12px;
    padding: 11px 26px;
    font-size: 14px;
    font-weight: 600;
    color: #fff;
    background: #6366F1;
    cursor: pointer;
  }
  button:hover { background: #818CF8; }
  #state { min-height: 18px; margin-top: 14px; font-size: 12px; color: #9BAAC0; }
  .port { margin-top: 18px; font-size: 11px; color: #475569; }
</style>
</head>
<body>
  <main class="card">
    %s
    <h1>%s</h1>
    <p>%s</p>
    <p class="hint">%s</p>
    <button type="button" onclick="retry()">Reintentar</button>
    <div id="state"></div>
    <div class="port">127.0.0.1:%d</div>
  </main>
  <script>
    function retry() {
      document.getElementById("state").textContent = "Reintentando…";
      try { if (window.idupiRetry) window.idupiRetry(); } catch (e) {}
    }
  </script>
</body>
</html>`, drop, title, body, hint, port)
}
