//go:build windows

package main

import (
	"fmt"
	"syscall"
	"unsafe"
)

// A dedicated hidden window owns the tray icon and the global hotkey. It is a
// normal (not WS_EX_NOACTIVATE) window so TrackPopupMenu can take the
// foreground and the menu dismisses on an outside click, while the bubble
// itself never steals focus from whatever the owner is writing.

const (
	trayClassName = "IDUPIDeskTray"
	hotkeyID      = 1
	// stopHotkeyID is the panic stop for computer control (Ctrl+Alt+Esc).
	stopHotkeyID = 2

	menuOpen = 1
	menuHide = 2
	menuQuit = 3
	menuStop = 4

	// menuMonitorBase is the first id of the "Mover a pantalla" submenu. The
	// index is only a menu command id; identity always comes from SzDevice.
	menuMonitorBase = 100
	maxTrayMonitors = 16
)

type trayIcon struct {
	hwnd    uintptr
	icon    uintptr
	present bool
}

var (
	activeTray *app
	// trayClicks is touched only by the tray window thread, which also runs
	// the menu and the hotkeys.
	trayClicks trayClickTracker
)

func (a *app) createTrayWindow() error {
	activeTray = a
	hinst, _, _ := procGetModuleHandleW.Call(0)
	className := utf16Ptr(trayClassName)
	wc := wndClassEx{
		CbSize:        uint32(unsafe.Sizeof(wndClassEx{})),
		LpfnWndProc:   syscall.NewCallback(trayWndProc),
		HInstance:     hinst,
		LpszClassName: className,
	}
	if r, _, callErr := procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
		a.logf("bandeja: RegisterClassExW falló (%v)", callErr)
	}
	hwnd, _, err := procCreateWindowExW.Call(
		0,
		uintptr(unsafe.Pointer(className)),
		uintptr(unsafe.Pointer(utf16Ptr("IDUPI Desk"))),
		uintptr(wsPopup),
		0, 0, 0, 0,
		0, 0, hinst, 0,
	)
	if hwnd == 0 {
		return fmt.Errorf("CreateWindowExW devolvió 0 (%v)", err)
	}
	a.hotkeyWindow = hwnd
	a.tray.hwnd = hwnd
	return nil
}

func (a *app) addTray() {
	size := int(metric(smCxSmIcon))
	if size <= 0 {
		size = 16
	}
	icon := createMessageIcon(size, renderIcon(size))
	nid := notifyIconData{
		CbSize:           uint32(unsafe.Sizeof(notifyIconData{})),
		HWnd:             a.tray.hwnd,
		UID:              1,
		UFlags:           nifMessage | nifIcon | nifTip | nifShowTip,
		UCallbackMessage: trayCallbackMsg,
		HIcon:            icon,
	}
	copyUTF16(nid.SzTip[:], a.trayTip())
	r, _, _ := procShellNotifyIconW.Call(nimAdd, uintptr(unsafe.Pointer(&nid)))
	if r == 0 {
		a.logf("bandeja: Shell_NotifyIcon(NIM_ADD) falló")
		if icon != 0 {
			procDestroyIcon.Call(icon)
		}
		return
	}
	a.tray.icon = icon
	a.tray.present = true
	nid.UVersion = notifyVersion4
	procShellNotifyIconW.Call(nimSetVer, uintptr(unsafe.Pointer(&nid)))
}

func (a *app) removeTray() {
	if !a.tray.present {
		return
	}
	nid := notifyIconData{
		CbSize: uint32(unsafe.Sizeof(notifyIconData{})),
		HWnd:   a.tray.hwnd,
		UID:    1,
	}
	procShellNotifyIconW.Call(nimDelete, uintptr(unsafe.Pointer(&nid)))
	if a.tray.icon != 0 {
		procDestroyIcon.Call(a.tray.icon)
		a.tray.icon = 0
	}
	a.tray.present = false
}

func (a *app) trayTip() string {
	a.uiMu.Lock()
	unread := a.unread
	status := a.status
	a.uiMu.Unlock()
	tip := "IDUPI Desk"
	if a.isControlling() {
		tip += " · controlando la PC"
	}
	if unread > 0 {
		tip += " · " + itoa(unread) + " sin leer"
	}
	switch status {
	case serverOffline:
		tip += " · servidor no disponible"
	case serverUnauthorized:
		tip += " · token no aceptado"
	}
	return tip
}

func (a *app) updateTrayTip() {
	if !a.tray.present {
		return
	}
	nid := notifyIconData{
		CbSize: uint32(unsafe.Sizeof(notifyIconData{})),
		HWnd:   a.tray.hwnd,
		UID:    1,
		UFlags: nifTip | nifShowTip,
	}
	copyUTF16(nid.SzTip[:], a.trayTip())
	procShellNotifyIconW.Call(nimModify, uintptr(unsafe.Pointer(&nid)))
}

func (a *app) balloon(title, text string, flags uint32) {
	if !a.tray.present {
		return
	}
	nid := notifyIconData{
		CbSize:      uint32(unsafe.Sizeof(notifyIconData{})),
		HWnd:        a.tray.hwnd,
		UID:         1,
		UFlags:      nifInfo,
		DwInfoFlags: flags,
	}
	copyUTF16(nid.SzInfo[:], text)
	copyUTF16(nid.SzInfoTitle[:], title)
	procShellNotifyIconW.Call(nimModify, uintptr(unsafe.Pointer(&nid)))
}

// dismissBalloon clears a balloon the tray still shows. It carries no text of
// its own and never touches the tray tooltip or the badge.
func (a *app) dismissBalloon() {
	if !a.tray.present {
		return
	}
	nid := notifyIconData{
		CbSize: uint32(unsafe.Sizeof(notifyIconData{})),
		HWnd:   a.tray.hwnd,
		UID:    1,
		UFlags: nifInfo,
	}
	copyUTF16(nid.SzInfo[:], "")
	copyUTF16(nid.SzInfoTitle[:], "")
	procShellNotifyIconW.Call(nimModify, uintptr(unsafe.Pointer(&nid)))
}

func (a *app) registerHotkey() {
	a.registerOneHotkey(hotkeyID, a.cfg.Hotkey)
	a.registerOneHotkey(stopHotkeyID, a.cfg.StopHotkey)
}

func (a *app) registerOneHotkey(id uintptr, spec string) {
	hk, err := parseHotkey(spec)
	if err != nil {
		a.logf("atajo: %v", err)
		return
	}
	r, _, _ := procRegisterHotKey.Call(a.hotkeyWindow, id, uintptr(hk.Mods|modNoRepeat), uintptr(hk.VK))
	if r == 0 {
		a.logf("atajo: no se pudo registrar %q (¿ya está en uso?)", spec)
		return
	}
	a.logf("atajo: registrado %q", spec)
}

func (a *app) unregisterHotkey() {
	if a.hotkeyWindow != 0 {
		procUnregisterHotKey.Call(a.hotkeyWindow, hotkeyID)
		procUnregisterHotKey.Call(a.hotkeyWindow, stopHotkeyID)
	}
}

func (a *app) showTrayMenu() {
	menu, _, _ := procCreatePopupMenu.Call()
	if menu == 0 {
		return
	}
	defer procDestroyMenu.Call(menu)

	visible := a.panel != nil && a.panel.visibleNow()
	openFlags := uintptr(mfString)
	hideFlags := uintptr(mfString)
	if visible {
		openFlags |= mfGrayed
	} else {
		hideFlags |= mfGrayed
	}
	procAppendMenuW.Call(menu, openFlags, menuOpen, uintptr(unsafe.Pointer(utf16Ptr("Abrir"))))
	procAppendMenuW.Call(menu, hideFlags, menuHide, uintptr(unsafe.Pointer(utf16Ptr("Ocultar"))))
	procAppendMenuW.Call(menu, mfSeparator, 0, 0)
	a.appendMonitorMenu(menu)
	procAppendMenuW.Call(menu, mfSeparator, 0, 0)
	procAppendMenuW.Call(menu, mfString, menuStop, uintptr(unsafe.Pointer(utf16Ptr("Detener el control del PC"))))
	procAppendMenuW.Call(menu, mfSeparator, 0, 0)
	procAppendMenuW.Call(menu, mfString, menuQuit, uintptr(unsafe.Pointer(utf16Ptr("Salir"))))

	// The classic tray-menu dance: foreground the owner first so the menu is
	// dismissed when the owner clicks elsewhere, and post WM_NULL afterwards.
	procSetForegroundWindow.Call(a.hotkeyWindow)
	pt := getCursorPos()
	cmd, _, _ := procTrackPopupMenu.Call(
		menu,
		tpmReturnCmd|tpmRightButton|tpmNonotify,
		uintptr(pt.X), uintptr(pt.Y), 0,
		a.hotkeyWindow, 0,
	)
	procPostMessageW.Call(a.hotkeyWindow, 0 /* WM_NULL */, 0, 0)

	switch int(cmd) {
	case menuOpen:
		a.noteOwnerPanel(true)
		a.showPanel()
	case menuHide:
		a.noteOwnerPanel(false)
		a.hidePanel()
	case menuStop:
		a.stopComputerControl()
	case menuQuit:
		a.quit()
	default:
		if cmd >= menuMonitorBase && cmd < menuMonitorBase+maxTrayMonitors {
			monitors := a.deskMonitors()
			index := int(cmd - menuMonitorBase)
			if index < len(monitors) {
				a.moveToMonitor(monitors[index])
			}
		}
	}
}

// appendMonitorMenu builds the "Mover a pantalla" submenu from the live
// topology. The command id is only a slot; the chosen monitor is looked up by
// its device name before the shared move helper runs.
func (a *app) appendMonitorMenu(parent uintptr) {
	// Enumerate now, not from the startup cache: a monitor plugged or
	// unplugged while the shell runs must appear (or disappear) in the menu.
	monitors := enumerateDeskMonitors()
	a.stateMu.Lock()
	a.monitors = monitors
	a.stateMu.Unlock()
	if len(monitors) == 0 {
		return
	}
	submenu, _, _ := procCreatePopupMenu.Call()
	if submenu == 0 {
		return
	}
	for i, m := range monitors {
		if i >= maxTrayMonitors {
			break
		}
		label := m.Name
		if m.Primary {
			label += " (principal)"
		}
		procAppendMenuW.Call(submenu, uintptr(mfString), uintptr(menuMonitorBase+i), uintptr(unsafe.Pointer(utf16Ptr(label))))
	}
	if r, _, _ := procAppendMenuW.Call(parent, uintptr(mfPopup|mfString), submenu, uintptr(unsafe.Pointer(utf16Ptr("Mover a pantalla")))); r == 0 {
		// The parent never took ownership: destroy the orphan submenu.
		procDestroyMenu.Call(submenu)
	}
}

func trayWndProc(hwnd, msg, wp, lp uintptr) uintptr {
	a := activeTray
	if a == nil {
		return defWindowProc(hwnd, msg, wp, lp)
	}
	switch msg {
	case trayCallbackMsg:
		switch lp {
		case wmLButtonUp:
			// A double-click reports DBLCLK between its two ups; the tracker
			// swallows the second up so it does not close what the first
			// opened.
			if trayClicks.leftUp() {
				a.togglePanel("bandeja")
			}
		case wmLButtonDblClk:
			trayClicks.doubleClick()
		case wmRButtonUp, wmContextMenu:
			a.showTrayMenu()
		case ninBalloonUserClick:
			turnID := a.pendingTurnNoticeID()
			a.noteOwnerPanel(true)
			a.showPanel()
			if turnID != "" && a.panel != nil {
				a.panel.openTurn(turnID)
			}
		}
		return 0
	case wmHotkey:
		switch wp {
		case hotkeyID:
			a.togglePanel("atajo")
		case stopHotkeyID:
			// Panic stop: never depend on the panel being open or focused.
			a.stopComputerControl()
		}
		return 0
	case wmDestroy:
		procPostQuitMessage.Call(0)
		return 0
	}
	return defWindowProc(hwnd, msg, wp, lp)
}

func (a *app) quit() {
	if a.quitting.Swap(true) {
		return
	}
	a.logf("salida solicitada")
	a.persistBubbleRect()
	if a.panel != nil {
		a.panel.persistRect()
		a.panel.destroy()
	}
	a.unregisterHotkey()
	a.removeTray()
	a.cancel()
	if hwnd := a.bubbleHWND.Load(); hwnd != 0 {
		procDestroyWindow.Call(hwnd)
	}
	if a.hotkeyWindow != 0 {
		procDestroyWindow.Call(a.hotkeyWindow)
	}
}

// --- small helpers ----------------------------------------------------------

func metric(index int32) int32 {
	r, _, _ := procGetSystemMetrics.Call(uintptr(index))
	return int32(r)
}

func copyUTF16(dst []uint16, s string) {
	if len(dst) == 0 {
		return
	}
	max := len(dst) - 1
	count := 0
	for _, r := range s {
		var buf [2]uint16
		n := encodeUTF16(buf[:], r)
		if count+n > max {
			break
		}
		copy(dst[count:], buf[:n])
		count += n
	}
	dst[count] = 0
}

func encodeUTF16(dst []uint16, r rune) int {
	if r < 0x10000 {
		dst[0] = uint16(r)
		return 1
	}
	r -= 0x10000
	dst[0] = uint16(0xD800 + (r >> 10))
	dst[1] = uint16(0xDC00 + (r & 0x3FF))
	return 2
}

func itoa(v int) string {
	if v == 0 {
		return "0"
	}
	neg := v < 0
	if neg {
		v = -v
	}
	var buf [20]byte
	i := len(buf)
	for v > 0 {
		i--
		buf[i] = byte('0' + v%10)
		v /= 10
	}
	if neg {
		i--
		buf[i] = '-'
	}
	return string(buf[i:])
}
