//go:build windows

package main

import (
	"fmt"
	"os"
	"path/filepath"
	"syscall"
	"unsafe"
)

// idupi-desk: the native floating bubble for IDUPI Desk (G4b).
//
// The bubble is a frameless, always-on-top, per-pixel-alpha window drawn in Go.
// Clicking it (or Ctrl+Alt+Space, or the tray icon) shows a WebView2 panel with
// the server's /desk page. The shell owns no product logic: it only hosts the
// page, uploads dropped files to /api/v1/desk/attachments and counts
// notifications from /api/v1/desk/stream.

func main() {
	if err := run(); err != nil {
		messageBox(err.Error(), "IDUPI Desk", mbOK|mbIconError)
		os.Exit(1)
	}
}

func run() error {
	enableDPIAwareness()
	hideOwnConsole()

	cwd, _ := os.Getwd()
	exeDir := ""
	if exe, err := os.Executable(); err == nil {
		exeDir = filepath.Dir(exe)
	}
	cfg, err := parseConfig(configInput{
		args:     os.Args[1:],
		getenv:   os.Getenv,
		exeDir:   exeDir,
		cwd:      cwd,
		readFile: os.ReadFile,
		stat: func(path string) error {
			_, statErr := os.Stat(path)
			return statErr
		},
	})
	if err != nil {
		return err
	}

	log := newLogger(filepath.Join(cfg.DataDir, "desk-shell.log"))
	defer log.close()
	log.printf("inicio: puerto=%d atajo=%q token=%s", cfg.Port, cfg.Hotkey, tokenPresence(cfg))

	a := newApp(cfg, log)

	first, showEvent := a.claimInstance()
	if !first {
		// Another instance owns the bubble: ask it to show the panel and leave.
		if showEvent != 0 {
			procSetEvent.Call(showEvent)
		}
		log.printf("segunda instancia: se delega en la existente")
		return nil
	}
	a.showEvent = showEvent

	if err := a.createTrayWindow(); err != nil {
		return fmt.Errorf("no se pudo crear la ventana de la bandeja: %v", errKind(err))
	}
	a.addTray()
	a.registerHotkey()

	// The panel object exists before the bubble so the animator can read its
	// visibility from the first tick. Creating it only starts its own goroutine.
	a.startPanel()

	if err := a.createBubble(); err != nil {
		return fmt.Errorf("no se pudo crear la burbuja: %v", errKind(err))
	}
	// The terminal bookmark is optional too; the panel/drawer remain usable
	// without its separate native window.
	if err := a.createTerminalTab(); err != nil {
		a.logf("terminal-tab: sin ventana (%v)", errKind(err))
	}
	// The cell-division overlay is optional: when it cannot be created the
	// panel keeps opening and closing instantly, exactly as before.
	if err := a.createCellOverlay(); err != nil {
		a.logf("celldivision: sin animación (%v)", errKind(err))
	}

	go a.runProbe()
	go a.runSSE()
	// The theme is fetched once at startup; the stream keeps it live and the
	// reconnect path re-fetches it.
	go a.syncTheme()
	go a.watchInstanceEvent()

	a.messageLoop()
	a.shutdown()
	return nil
}

// claimInstance creates the single-instance mutex and the activation event.
// Windows reports ERROR_ALREADY_EXISTS when another process owns the mutex;
// the event handle still opens that process's event so this one can signal it.
func (a *app) claimInstance() (bool, uintptr) {
	mutexName := utf16Ptr("Local\\idupi-desk-shell-single")
	h, _, callErr := procCreateMutexW.Call(0, 0, uintptr(unsafe.Pointer(mutexName)))
	if h == 0 {
		a.logf("instancia: no se pudo crear el mutex (%v); sigo sin guardia", errKind(callErr))
	}
	eventName := utf16Ptr("Local\\idupi-desk-shell-show")
	ev, _, _ := procCreateEventW.Call(0, 0, 0, uintptr(unsafe.Pointer(eventName)))
	a.singleMutex = h

	if errno, ok := callErr.(syscall.Errno); ok && errno == errorAlreadyExists {
		return false, ev
	}
	return true, ev
}

func (a *app) watchInstanceEvent() {
	for {
		if a.quitting.Load() || a.showEvent == 0 {
			return
		}
		r, _, _ := procWaitForSingleObj.Call(a.showEvent, 3000)
		if a.quitting.Load() {
			return
		}
		if r == 0 { // WAIT_OBJECT_0: another launch asked for the panel
			a.logf("instancia: activación externa")
			a.noteOwnerPanel(true)
			a.showPanel()
		}
	}
}

func (a *app) messageLoop() {
	var msg winMsg
	for {
		ret, _, _ := procGetMessageW.Call(uintptr(unsafe.Pointer(&msg)), 0, 0, 0)
		if int32(ret) <= 0 {
			return
		}
		procTranslateMessage.Call(uintptr(unsafe.Pointer(&msg)))
		procDispatchMessageW.Call(uintptr(unsafe.Pointer(&msg)))
	}
}

func (a *app) shutdown() {
	if a.quitting.CompareAndSwap(false, true) {
		a.persistBubbleRect()
		if a.panel != nil {
			a.panel.persistRect()
		}
	}
	a.stopCellDivision()
	a.retract.stop()
	a.destroyTerminalTab()
	a.stopBubbleAnimator()
	a.unregisterHotkey()
	a.removeTray()
	a.cancel()
	a.logf("fin")
}

// hideOwnConsole hides the console window only when this process owns it alone.
// Launched from a terminal it inherits the parent's console, and hiding that
// would erase the owner's window; launched detached (start-server -Desk) the
// count is one, so the stray console disappears.
func hideOwnConsole() {
	hwnd, _, _ := procGetConsoleWindow.Call()
	if hwnd == 0 {
		return
	}
	var pids [8]uint32
	n, _, _ := procGetConsolePids.Call(uintptr(unsafe.Pointer(&pids[0])), uintptr(len(pids)))
	if n == 1 {
		showWindow(hwnd, swHide)
	}
}

func tokenPresence(cfg Config) string {
	if cfg.Token != "" {
		return "configurado"
	}
	if cfg.TokenFile != "" {
		return "archivo vacío"
	}
	return "ausente"
}
