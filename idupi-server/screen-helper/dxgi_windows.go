//go:build windows

package main

import (
	"errors"
	"fmt"
	"os"
	"syscall"
	"time"
	"unsafe"
)

// DXGI Desktop Duplication capture.
//
// GDI's StretchBlt from the screen DC costs 21-28 ms per 1080p frame on the
// development PC whatever the target scale (measured with `go test -bench`),
// and it is the floor under every other optimisation: the encoder and the
// diff are now cheaper than the capture. Desktop Duplication asks the GPU for
// the composed desktop and copies it into a staging texture, which is a few
// milliseconds.
//
// It is an ACCELERATOR, never a requirement: the caller falls back to GDI on
// any error (no GPU session, a UAC/secure desktop, an RDP session, a display
// mode change...), so a failure here costs speed, not the stream. Only
// native-size captures use it; a downscaled one keeps GDI's HALFTONE resize.
//
// COM is driven through raw vtable calls (no cgo). The method indexes below
// are the positions in the interface vtables, counting IUnknown (0-2) and the
// base interfaces first.

var (
	dxgiDLL  = syscall.NewLazyDLL("dxgi.dll")
	d3d11DLL = syscall.NewLazyDLL("d3d11.dll")

	procCreateDXGIFactory = dxgiDLL.NewProc("CreateDXGIFactory")
	procD3D11CreateDevice = d3d11DLL.NewProc("D3D11CreateDevice")
)

var (
	iidDXGIFactory   = guid{0x7b7166ec, 0x21c7, 0x44ae, [8]byte{0xb2, 0x1a, 0xc9, 0xae, 0x32, 0x1a, 0xe3, 0x69}}
	iidDXGIOutput1   = guid{0x00cddea8, 0x939b, 0x4b83, [8]byte{0xa3, 0x40, 0xa6, 0x85, 0x22, 0x66, 0x66, 0xcc}}
	iidID3D11Texture = guid{0x6f15aaf2, 0xd208, 0x4e89, [8]byte{0x9a, 0xb4, 0x48, 0x95, 0x35, 0xd3, 0x4f, 0x9c}}
)

const (
	hrWaitTimeout = 0x887A0027 // DXGI_ERROR_WAIT_TIMEOUT: no new desktop frame yet
	hrNotFound    = 0x887A0002 // DXGI_ERROR_NOT_FOUND: ran past the last adapter/output

	vtQueryInterface = 0

	vtFactoryEnumAdapters = 7  // IDXGIFactory::EnumAdapters
	vtAdapterEnumOutputs  = 7  // IDXGIAdapter::EnumOutputs
	vtOutputGetDesc       = 7  // IDXGIOutput::GetDesc
	vtOutput1Duplicate    = 22 // IDXGIOutput1::DuplicateOutput
	vtDupGetDesc          = 7  // IDXGIOutputDuplication::GetDesc
	vtDupAcquireNextFrame = 8
	vtDupReleaseFrame     = 14
	vtDeviceCreateTexture = 5  // ID3D11Device::CreateTexture2D
	vtContextMap          = 14 // ID3D11DeviceContext::Map
	vtContextUnmap        = 15
	vtContextCopyResource = 47

	d3dDriverUnknown   = 0
	d3dDriverHardware  = 1
	d3d11SDKVersion    = 7
	d3d11UsageStaging  = 3
	d3d11CPUAccessRead = 0x20000
	d3d11MapRead       = 1
	dxgiFormatBGRA8    = 87
	dxgiRotationNone   = 1 // DXGI_MODE_ROTATION_IDENTITY

	// After a failure, stay on GDI this long before trying DXGI again.
	dxgiRetryAfter = 5 * time.Second

	// A fresh duplication may need a moment before its first real image;
	// afterwards a quiet desktop simply has nothing new and we reuse the last.
	dxgiFirstFrameWait = 250 * time.Millisecond
)

// comCall invokes method `index` of the COM object `obj` (this pointer first).
// comVtable and comRelease live next to the audio code that shares them.
func comCall(obj uintptr, index int, args ...uintptr) uintptr {
	all := make([]uintptr, 0, len(args)+1)
	all = append(all, obj)
	all = append(all, args...)
	r, _, _ := syscall.SyscallN(comVtable(obj, index), all...)
	return r
}

func hrFailed(r uintptr) bool { return int32(uint32(r)) < 0 }
func hrIs(r uintptr, code uint32) bool {
	return uint32(r) == code
}

// dxgiState is one live duplication of one output. Everything the COM calls
// write into lives in this heap object so no stack address is ever handed to
// the OS as a bare uintptr.
type dxgiState struct {
	mon     Monitor
	device  uintptr
	context uintptr
	dup     uintptr
	staging uintptr
	w, h    int
	primed  bool // the staging texture holds a real desktop frame

	out     uintptr    // scratch: an interface pointer out-param
	out2    uintptr    // scratch: a second one
	info    [48]byte   // DXGI_OUTDUPL_FRAME_INFO
	outDesc [96]byte   // DXGI_OUTPUT_DESC
	dupDesc [10]uint32 // DXGI_OUTDUPL_DESC
	texDesc [11]uint32 // D3D11_TEXTURE2D_DESC
	mapped  struct {   // D3D11_MAPPED_SUBRESOURCE
		pData      uintptr
		rowPitch   uint32
		depthPitch uint32
	}
}

func (s *dxgiState) close() {
	comRelease(s.staging)
	comRelease(s.dup)
	comRelease(s.context)
	comRelease(s.device)
	s.staging, s.dup, s.context, s.device = 0, 0, 0, 0
}

// newDXGIState finds the output at m's desktop position, creates a D3D11
// device on its adapter, and starts duplicating it.
func newDXGIState(m Monitor) (*dxgiState, error) {
	if err := dxgiDLL.Load(); err != nil {
		return nil, err
	}
	if err := d3d11DLL.Load(); err != nil {
		return nil, err
	}
	s := &dxgiState{mon: m}
	ok := false
	defer func() {
		if !ok {
			s.close()
		}
	}()

	var factory uintptr
	if r, _, _ := procCreateDXGIFactory.Call(
		uintptr(unsafe.Pointer(&iidDXGIFactory)), uintptr(unsafe.Pointer(&factory))); r != 0 || factory == 0 {
		return nil, fmt.Errorf("CreateDXGIFactory failed: 0x%08x", uint32(r))
	}
	defer comRelease(factory)

	var adapter, output uintptr
	defer func() { comRelease(adapter); comRelease(output) }()
	found := false
	for a := 0; !found; a++ {
		comRelease(adapter)
		adapter = 0
		hr := comCall(factory, vtFactoryEnumAdapters, uintptr(a), uintptr(unsafe.Pointer(&s.out)))
		if hrFailed(hr) {
			break // DXGI_ERROR_NOT_FOUND: no more adapters
		}
		adapter = s.out
		for o := 0; ; o++ {
			s.out = 0
			if hr := comCall(adapter, vtAdapterEnumOutputs, uintptr(o), uintptr(unsafe.Pointer(&s.out))); hrFailed(hr) {
				break
			}
			candidate := s.out
			if hr := comCall(candidate, vtOutputGetDesc, uintptr(unsafe.Pointer(&s.outDesc[0]))); !hrFailed(hr) {
				// DesktopCoordinates sits after the 32-char device name.
				left := int32(*(*uint32)(unsafe.Pointer(&s.outDesc[64])))
				top := int32(*(*uint32)(unsafe.Pointer(&s.outDesc[68])))
				right := int32(*(*uint32)(unsafe.Pointer(&s.outDesc[72])))
				bottom := int32(*(*uint32)(unsafe.Pointer(&s.outDesc[76])))
				rotation := *(*uint32)(unsafe.Pointer(&s.outDesc[84]))
				// Origin AND size: a sub-rectangle that merely starts at a
				// monitor's corner (an agent screenshot) is not that output.
				if left == m.X && top == m.Y && right-left == m.Width && bottom-top == m.Height &&
					rotation == dxgiRotationNone {
					output = candidate
					found = true
					break
				}
			}
			comRelease(candidate)
		}
	}
	if !found || output == 0 {
		return nil, errors.New("no unrotated DXGI output at the monitor's desktop position")
	}

	s.out = 0
	if hr := comCall(output, vtQueryInterface, uintptr(unsafe.Pointer(&iidDXGIOutput1)), uintptr(unsafe.Pointer(&s.out))); hrFailed(hr) {
		return nil, fmt.Errorf("IDXGIOutput1 unavailable: 0x%08x", uint32(hr))
	}
	output1 := s.out
	defer comRelease(output1)

	// The device must live on the GPU that drives the output. Asking for that
	// adapter explicitly is the textbook way, but on the development PC (one
	// RTX 3060 listed as two adapters) DuplicateOutput then answers
	// E_INVALIDARG, while the default hardware device duplicates fine. Try the
	// explicit adapter first and the default device second; the caller still
	// has GDI if neither works.
	var lastErr error
	for _, v := range []struct {
		name    string
		adapter uintptr
		driver  uintptr
	}{
		{"explicit adapter", adapter, d3dDriverUnknown},
		{"default hardware", 0, d3dDriverHardware},
	} {
		comRelease(s.dup)
		comRelease(s.context)
		comRelease(s.device)
		s.dup, s.context, s.device = 0, 0, 0
		hr, _, _ := procD3D11CreateDevice.Call(
			v.adapter, v.driver, 0, 0, 0, 0, d3d11SDKVersion,
			uintptr(unsafe.Pointer(&s.device)), 0, uintptr(unsafe.Pointer(&s.context)))
		if hrFailed(hr) || s.device == 0 || s.context == 0 {
			lastErr = fmt.Errorf("D3D11CreateDevice (%s) failed: 0x%08x", v.name, uint32(hr))
			continue
		}
		if hr := comCall(output1, vtOutput1Duplicate, s.device, uintptr(unsafe.Pointer(&s.dup))); hrFailed(hr) || s.dup == 0 {
			lastErr = fmt.Errorf("DuplicateOutput (%s) failed: 0x%08x", v.name, uint32(hr))
			continue
		}
		lastErr = nil
		break
	}
	if lastErr != nil {
		return nil, lastErr
	}

	comCall(s.dup, vtDupGetDesc, uintptr(unsafe.Pointer(&s.dupDesc[0])))
	s.w, s.h = int(s.dupDesc[0]), int(s.dupDesc[1])
	if s.w != int(m.Width) || s.h != int(m.Height) {
		return nil, fmt.Errorf("duplication is %dx%d, monitor is %dx%d", s.w, s.h, m.Width, m.Height)
	}

	s.texDesc = [11]uint32{
		uint32(s.w), uint32(s.h), 1, 1, dxgiFormatBGRA8,
		1, 0, // SampleDesc: count, quality
		d3d11UsageStaging, 0, d3d11CPUAccessRead, 0,
	}
	if hr := comCall(s.device, vtDeviceCreateTexture, uintptr(unsafe.Pointer(&s.texDesc[0])), 0, uintptr(unsafe.Pointer(&s.staging))); hrFailed(hr) || s.staging == 0 {
		return nil, fmt.Errorf("CreateTexture2D(staging) failed: 0x%08x", uint32(hr))
	}
	ok = true
	return s, nil
}

// grab copies the current desktop into dst (tightly packed BGRA, w*h*4).
func (s *dxgiState) grab(dst []byte) error {
	deadline := time.Now().Add(dxgiFirstFrameWait)
	for {
		hr := comCall(s.dup, vtDupAcquireNextFrame, 0, uintptr(unsafe.Pointer(&s.info[0])), uintptr(unsafe.Pointer(&s.out)))
		switch {
		case hrIs(hr, hrWaitTimeout):
			// A quiet desktop: nothing new, the staging texture is current.
		case hrFailed(hr):
			return fmt.Errorf("AcquireNextFrame failed: 0x%08x", uint32(hr)) // incl. ACCESS_LOST
		default:
			resource := s.out
			// LastPresentTime (first field) is 0 when the frame carries only a
			// pointer update and NO desktop image -- the very first frame of a
			// new duplication is often exactly that, and copying it gives a
			// black picture.
			hasImage := *(*int64)(unsafe.Pointer(&s.info[0])) != 0
			qi := uintptr(0)
			if hasImage {
				s.out2 = 0
				qi = comCall(resource, vtQueryInterface, uintptr(unsafe.Pointer(&iidID3D11Texture)), uintptr(unsafe.Pointer(&s.out2)))
				if !hrFailed(qi) && s.out2 != 0 {
					comCall(s.context, vtContextCopyResource, s.staging, s.out2)
					s.primed = true
				}
				comRelease(s.out2)
			}
			comRelease(resource)
			comCall(s.dup, vtDupReleaseFrame)
			if hrFailed(qi) {
				return fmt.Errorf("frame is not a texture: 0x%08x", uint32(qi))
			}
		}
		if s.primed {
			break
		}
		if time.Now().After(deadline) {
			return errors.New("no desktop image yet")
		}
		time.Sleep(2 * time.Millisecond)
	}

	if hr := comCall(s.context, vtContextMap, s.staging, 0, d3d11MapRead, 0, uintptr(unsafe.Pointer(&s.mapped))); hrFailed(hr) {
		return fmt.Errorf("Map failed: 0x%08x", uint32(hr))
	}
	defer comCall(s.context, vtContextUnmap, s.staging, 0)
	pitch := int(s.mapped.rowPitch)
	src := unsafe.Slice((*byte)(unsafe.Pointer(s.mapped.pData)), pitch*s.h)
	return copyPitched(dst, src, s.w, s.h, pitch)
}

// monitorRect identifies one capture rectangle; each one that matches an
// output gets its own duplication, so a stream on one monitor and a screenshot
// of another do not keep tearing each other down.
type monitorRect struct{ x, y, w, h int32 }

func rectOf(m Monitor) monitorRect { return monitorRect{m.X, m.Y, m.Width, m.Height} }

var (
	dxgiStates  = map[monitorRect]*dxgiState{}
	dxgiRetryAt = map[monitorRect]time.Time{}
	dxgiLogged  = map[monitorRect]bool{}
	dxgiOff     = os.Getenv("IDUPI_CAPTURE") == "gdi" // escape hatch for debugging
)

// dxgiGrab fills dst with the monitor's native-size BGRA pixels through
// Desktop Duplication, or reports why it could not so the caller uses GDI.
// The helper handles one command at a time, so no locking is needed. A
// failure only affects ITS rectangle: it is closed and backed off on its own.
func dxgiGrab(m Monitor, dst []byte) (err error) {
	if dxgiOff {
		return errors.New("disabled by IDUPI_CAPTURE=gdi")
	}
	key := rectOf(m)
	if time.Now().Before(dxgiRetryAt[key]) {
		return errors.New("backing off after a recent failure")
	}
	defer func() {
		if r := recover(); r != nil {
			err = fmt.Errorf("dxgi panic: %v", r)
		}
		if err != nil {
			if st := dxgiStates[key]; st != nil {
				st.close()
				delete(dxgiStates, key)
			}
			dxgiRetryAt[key] = time.Now().Add(dxgiRetryAfter)
			if !dxgiLogged[key] {
				dxgiLogged[key] = true
				fmt.Fprintf(os.Stderr, "[capture] DXGI unavailable for %dx%d at (%d,%d), using GDI: %v\n", m.Width, m.Height, m.X, m.Y, err)
			}
		}
	}()

	st := dxgiStates[key]
	if st == nil {
		created, e := newDXGIState(m)
		if e != nil {
			return e
		}
		st = created
		dxgiStates[key] = st
	}
	if e := st.grab(dst); e != nil {
		return e
	}
	delete(dxgiLogged, key) // it works again: the next failure is news
	return nil
}
