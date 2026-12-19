//go:build windows

package main

import (
	"bufio"
	"fmt"
	"image/png"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"unsafe"
)

// Computer-use commands (G5a): the desk agent needs a saved PNG it can read
// and the identity of the window it is looking at. Both travel on the existing
// NDJSON protocol; no pixels cross stdout except the JSON meta.

var (
	dwmapi = syscall.NewLazyDLL("dwmapi.dll")

	procGetForegroundWindow       = user32.NewProc("GetForegroundWindow")
	procGetWindowTextW            = user32.NewProc("GetWindowTextW")
	procGetWindowThreadProcessId  = user32.NewProc("GetWindowThreadProcessId")
	procWindowFromPoint           = user32.NewProc("WindowFromPoint")
	procGetAncestor               = user32.NewProc("GetAncestor")
	procGetWindowRect             = user32.NewProc("GetWindowRect")
	procQueryFullProcessImageName = kernel32.NewProc("QueryFullProcessImageNameW")
	procCloseHandle               = kernel32.NewProc("CloseHandle")
	procDwmGetWindowAttribute     = dwmapi.NewProc("DwmGetWindowAttribute")
	procEnumWindows               = user32.NewProc("EnumWindows")
	procIsWindowVisible           = user32.NewProc("IsWindowVisible")
	procIsIconic                  = user32.NewProc("IsIconic")
)

const (
	gaRoot                  = 2
	processQueryLimitedInfo = 0x1000
	dwmWindowExtendedBounds = 9  // DWMWA_EXTENDED_FRAME_BOUNDS
	dwmCloaked              = 14 // DWMWA_CLOAKED
	maxListedWindows        = 150
)

// windowSnapshot is the privacy-minimal window descriptor the server needs for
// the blocklist and the risk classifier. It is returned to the local CLI, and
// it is never written to a log.
type windowSnapshot struct {
	Title      string `json:"title"`
	Process    string `json:"process"`
	PID        uint32 `json:"pid"`
	X          int32  `json:"x"`
	Y          int32  `json:"y"`
	Width      int32  `json:"width"`
	Height     int32  `json:"height"`
	Foreground bool   `json:"foreground,omitempty"`
}

// windowCommand answers the foreground window, or the window under a physical
// screenshot point when x/y are present. The server classifies it; the helper
// never decides policy.
func windowCommand(out *bufio.Writer, req *request) {
	foreground := snapshotWindow(foregroundWindow())
	target := foreground
	if req.NX != nil && req.NY != nil {
		x, y := int32(*req.NX), int32(*req.NY)
		if x < -100000 || x > 100000 || y < -100000 || y > 100000 {
			writeError(out, req.ID, fmt.Errorf("window point is out of range"))
			return
		}
		if hwnd := windowAtPoint(x, y); hwnd != 0 {
			target = snapshotWindow(hwnd)
		}
	}
	writeControl(out, req.ID, map[string]any{
		"ok":         true,
		"window":     target,
		"foreground": foreground,
	})
}

var (
	enumWindowsCollector []windowSnapshot
	enumForegroundHWND   uintptr
	enumWindowsProc      = syscall.NewCallback(enumWindowCallback)
)

func enumWindowCallback(hwnd, _ uintptr) uintptr {
	if len(enumWindowsCollector) >= maxListedWindows {
		return 0
	}
	if visible, _, _ := procIsWindowVisible.Call(hwnd); visible == 0 {
		return 1
	}
	if iconic, _, _ := procIsIconic.Call(hwnd); iconic != 0 {
		return 1
	}
	var cloaked uint32
	if res, _, _ := procDwmGetWindowAttribute.Call(hwnd, dwmCloaked, uintptr(unsafe.Pointer(&cloaked)), unsafe.Sizeof(cloaked)); res == 0 && cloaked != 0 {
		return 1
	}
	snapshot := snapshotWindow(hwnd)
	if snapshot.Width <= 0 || snapshot.Height <= 0 {
		return 1
	}
	snapshot.Foreground = hwnd == enumForegroundHWND
	enumWindowsCollector = append(enumWindowsCollector, snapshot)
	return 1
}

// windowsCommand lists the visible top-level windows in z-order: title,
// process and rect for each, with the foreground window flagged. The server
// applies its blocklist before anything reaches the agent.
func windowsCommand(out *bufio.Writer, req *request) {
	enumWindowsCollector = nil
	enumForegroundHWND = foregroundWindow()
	procEnumWindows.Call(enumWindowsProc, 0)
	windows := enumWindowsCollector
	enumWindowsCollector = nil
	if windows == nil {
		windows = []windowSnapshot{}
	}
	writeControl(out, req.ID, map[string]any{
		"ok":      true,
		"windows": windows,
	})
}

// cursorCommand reports the physical cursor position so the desk server can
// hand the owner's mouse back after an agent action (the agent drives its own
// pointer; the owner's hands stay where they were).
func cursorCommand(out *bufio.Writer, req *request) {
	pt := point{}
	if ok, _, _ := procGetCursorPos.Call(uintptr(unsafe.Pointer(&pt))); ok == 0 {
		writeError(out, req.ID, fmt.Errorf("could not read the cursor position"))
		return
	}
	writeControl(out, req.ID, map[string]any{
		"ok": true,
		"x":  pt.X,
		"y":  pt.Y,
	})
}

// screenshotCommand captures the virtual desktop (mode "desktop", default),
// the foreground window ("window") or one monitor ("monitor"), downscales it
// to at most req.Width on the longest edge and saves a PNG at req.Text. The
// PNG is what the desk agent Reads.
func screenshotCommand(out *bufio.Writer, req *request) {
	path := strings.TrimSpace(req.Text)
	if path == "" {
		writeError(out, req.ID, fmt.Errorf("screenshot needs a target path"))
		return
	}
	maxLong := 1280
	if req.Width != nil {
		// 16384 covers a multi-monitor virtual desktop at native size; the
		// capture never upscales, so a smaller screen stays untouched.
		maxLong = clampInt(*req.Width, 320, 16384)
	}

	monitors, err := enumerateMonitors()
	if err != nil {
		writeError(out, req.ID, err)
		return
	}
	all := make([]Bounds, 0, len(monitors))
	for _, monitor := range monitors {
		all = append(all, Bounds{X: monitor.X, Y: monitor.Y, W: monitor.Width, H: monitor.Height})
	}
	virtual := VirtualBounds(all)
	if virtual.W <= 0 || virtual.H <= 0 {
		writeError(out, req.ID, fmt.Errorf("no monitors to capture"))
		return
	}

	mode := strings.ToLower(strings.TrimSpace(req.Mode))
	if mode == "" {
		mode = "desktop"
	}
	windowOnly := mode == "window"
	monitorOnly := mode == "monitor"
	if !windowOnly && !monitorOnly && mode != "desktop" {
		writeError(out, req.ID, fmt.Errorf("unknown screenshot mode %q", mode))
		return
	}

	source := virtual
	var window windowSnapshot
	monitorIndex := -1
	var monitor Monitor
	if windowOnly {
		window = snapshotWindow(foregroundWindow())
		if window.Width <= 0 || window.Height <= 0 {
			writeError(out, req.ID, fmt.Errorf("there is no foreground window to capture"))
			return
		}
		source = intersectBounds(
			Bounds{X: window.X, Y: window.Y, W: window.Width, H: window.Height},
			virtual,
		)
		if source.W <= 0 || source.H <= 0 {
			writeError(out, req.ID, fmt.Errorf("the foreground window is off screen"))
			return
		}
	} else if monitorOnly {
		if req.Monitor == nil {
			writeError(out, req.ID, fmt.Errorf("screenshot monitor mode needs a monitor index"))
			return
		}
		selected, idx, ok := SelectBounds(all, *req.Monitor)
		if !ok {
			writeError(out, req.ID, fmt.Errorf("no monitor to capture"))
			return
		}
		source = selected
		monitorIndex = idx
		monitor = monitors[idx]
	}

	// Optional region: the caller already checked the blocklist; here it only
	// narrows the pixels to the owner's selection.
	var region *Bounds
	if req.RX != nil || req.RY != nil || req.RW != nil || req.RH != nil {
		if req.RX == nil || req.RY == nil || req.RW == nil || req.RH == nil {
			writeError(out, req.ID, fmt.Errorf("region needs rx, ry, rw and rh"))
			return
		}
		region = &Bounds{X: int32(*req.RX), Y: int32(*req.RY), W: int32(*req.RW), H: int32(*req.RH)}
	}
	source, reason := RegionBounds(source, region)
	if reason != "" {
		writeError(out, req.ID, fmt.Errorf("%s", reason))
		return
	}

	shotW, shotH := ShotSize(source.W, source.H, int32(maxLong))
	if shotW <= 0 || shotH <= 0 {
		writeError(out, req.ID, fmt.Errorf("degenerate screenshot size"))
		return
	}

	img, err := captureRGBA(Monitor{
		Name:   "desktop",
		X:      source.X,
		Y:      source.Y,
		Width:  source.W,
		Height: source.H,
	}, int(shotW), int(shotH))
	if err != nil {
		writeError(out, req.ID, err)
		return
	}

	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		writeError(out, req.ID, fmt.Errorf("could not create the screenshot folder: %v", err))
		return
	}
	file, err := os.Create(path)
	if err != nil {
		writeError(out, req.ID, fmt.Errorf("could not create the screenshot: %v", err))
		return
	}
	// BestSpeed: a 1280 px desktop PNG is a navigation aid, not an asset, and
	// the agent waits for it.
	encoder := png.Encoder{CompressionLevel: png.BestSpeed}
	if err := encoder.Encode(file, img); err != nil {
		file.Close()
		_ = os.Remove(path)
		writeError(out, req.ID, fmt.Errorf("png encode failed: %v", err))
		return
	}
	if err := file.Close(); err != nil {
		_ = os.Remove(path)
		writeError(out, req.ID, err)
		return
	}

	payload := map[string]any{
		"ok":     true,
		"path":   path,
		"width":  shotW,
		"height": shotH,
		"source": map[string]int32{
			"x":      source.X,
			"y":      source.Y,
			"width":  source.W,
			"height": source.H,
		},
	}
	if windowOnly {
		payload["window"] = window
	}
	if monitorOnly {
		payload["monitorIndex"] = monitorIndex
		payload["monitor"] = monitor
	}
	writeControl(out, req.ID, payload)
}

func foregroundWindow() uintptr {
	hwnd, _, _ := procGetForegroundWindow.Call()
	return hwnd
}

// windowAtPoint resolves the child under the point to its top-level window:
// the blocklist must judge the whole app, not a button.
func windowAtPoint(x, y int32) uintptr {
	packed := uintptr(uint32(x)) | uintptr(uint32(y))<<32
	hwnd, _, _ := procWindowFromPoint.Call(packed)
	if hwnd == 0 {
		return 0
	}
	if root, _, _ := procGetAncestor.Call(hwnd, gaRoot); root != 0 {
		return root
	}
	return hwnd
}

func snapshotWindow(hwnd uintptr) windowSnapshot {
	if hwnd == 0 {
		return windowSnapshot{}
	}
	snapshot := windowSnapshot{}

	var title [512]uint16
	if n, _, _ := procGetWindowTextW.Call(
		hwnd,
		uintptr(unsafe.Pointer(&title[0])),
		uintptr(len(title)),
	); n > 0 {
		snapshot.Title = syscall.UTF16ToString(title[:n])
	}

	var pid uint32
	procGetWindowThreadProcessId.Call(hwnd, uintptr(unsafe.Pointer(&pid)))
	snapshot.PID = pid
	snapshot.Process = processNameForPID(pid)

	var frame rect
	if result, _, _ := procDwmGetWindowAttribute.Call(
		hwnd,
		dwmWindowExtendedBounds,
		uintptr(unsafe.Pointer(&frame)),
		unsafe.Sizeof(frame),
	); result != 0 {
		// DWM is unavailable (older Windows, some remote sessions): the plain
		// window rect is the best available answer.
		if ok, _, _ := procGetWindowRect.Call(hwnd, uintptr(unsafe.Pointer(&frame))); ok == 0 {
			return snapshot
		}
	}
	snapshot.X = frame.Left
	snapshot.Y = frame.Top
	snapshot.Width = frame.Right - frame.Left
	snapshot.Height = frame.Bottom - frame.Top
	return snapshot
}

func processNameForPID(pid uint32) string {
	if pid == 0 {
		return ""
	}
	handle, _, _ := procOpenProcess.Call(processQueryLimitedInfo, 0, uintptr(pid))
	if handle == 0 {
		return ""
	}
	defer procCloseHandle.Call(handle)

	var path [1024]uint16
	size := uint32(len(path))
	if ok, _, _ := procQueryFullProcessImageName.Call(
		handle,
		0,
		uintptr(unsafe.Pointer(&path[0])),
		uintptr(unsafe.Pointer(&size)),
	); ok == 0 || size == 0 {
		return ""
	}
	return ProcessBaseName(syscall.UTF16ToString(path[:size]))
}

func intersectBounds(a, b Bounds) Bounds {
	x1 := maxInt32(a.X, b.X)
	y1 := maxInt32(a.Y, b.Y)
	x2 := minInt32(a.X+a.W, b.X+b.W)
	y2 := minInt32(a.Y+a.H, b.Y+b.H)
	if x2 <= x1 || y2 <= y1 {
		return Bounds{}
	}
	return Bounds{X: x1, Y: y1, W: x2 - x1, H: y2 - y1}
}

func maxInt32(a, b int32) int32 {
	if a > b {
		return a
	}
	return b
}

func minInt32(a, b int32) int32 {
	if a < b {
		return a
	}
	return b
}
