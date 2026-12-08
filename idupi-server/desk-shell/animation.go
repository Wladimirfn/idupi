package main

import (
	"math"
	"sync"
	"sync/atomic"
	"time"
)

// The bubble's frame driver. A single goroutine steps the liquid physics with
// the real elapsed time, rasterises the sprite away from the window thread and
// posts one redraw at a time; the window thread only uploads the newest frame.
//
// Cadence: ~30 fps while the water is moving, ~10 fps when the bubble is idle
// and calm, and a slow poll while the window is hidden. Rasterising off the UI
// thread keeps the message loop responsive during drags.
const (
	bubbleActiveInterval = 33 * time.Millisecond
	bubbleIdleInterval   = 100 * time.Millisecond
	bubbleHiddenInterval = 250 * time.Millisecond
	bubbleBreathPeriod   = 4.2 // seconds, matching the phone's idle animation
)

// bubbleFrameState is what the animator needs to know each tick.
type bubbleFrameState struct {
	opts      bubbleOptions
	panelOpen bool
}

type animCommandKind int

const (
	animSplash animCommandKind = iota
	animPanelOpened
	animPanelClosed
	animDrag
	animSnap
)

type animCommand struct {
	kind          animCommandKind
	strength      float64
	edgeDirection float64
	dx, dy        float64
	dt            float64
}

type bubbleAnimator struct {
	size      int
	post      func()
	visible   func() bool
	readState func() bubbleFrameState

	mu       sync.Mutex
	frames   [2][]byte
	active   int
	hasFrame bool

	// Owned by the animation goroutine.
	renderer   *bubbleRenderer
	physics    *liquidPhysics
	breath     float64
	lastState  bubbleFrameState
	haveLast   bool
	wasVisible bool

	pending atomic.Bool

	cmds   chan animCommand
	wakeCh chan struct{}
	stopCh chan struct{}
	done   chan struct{}
	stop   sync.Once
}

func newBubbleAnimator(size int, post func(), visible func() bool, readState func() bubbleFrameState) *bubbleAnimator {
	if size < 8 {
		size = 8
	}
	an := &bubbleAnimator{
		size:      size,
		post:      post,
		visible:   visible,
		readState: readState,
		frames:    [2][]byte{make([]byte, size*size*4), make([]byte, size*size*4)},
		cmds:      make(chan animCommand, 8),
		wakeCh:    make(chan struct{}, 1),
		stopCh:    make(chan struct{}),
		done:      make(chan struct{}),
	}
	state := an.state()
	an.lastState = state
	an.haveLast = true
	an.renderer = newBubbleRenderer(size, state.opts)
	target := fillTargetForState(state.opts.State)
	if state.panelOpen {
		target = liquidDrainedFill
	}
	an.physics = newLiquidPhysics(target)
	an.renderFrameInto(an.physics.snapshot(), 1)
	return an
}

// start runs the animation loop; the first frame already exists.
func (an *bubbleAnimator) start() {
	go an.run()
}

// stop ends the loop and waits for it, at most one frame.
func (an *bubbleAnimator) stopAnimator() {
	an.stop.Do(func() { close(an.stopCh) })
	select {
	case <-an.done:
	case <-time.After(500 * time.Millisecond):
	}
}

// withReadyFrame clears the pending-redraw flag and hands the newest frame to
// fn while holding the lock, so the producer never overwrites it mid-upload.
func (an *bubbleAnimator) withReadyFrame(fn func([]byte)) bool {
	an.mu.Lock()
	defer an.mu.Unlock()
	an.pending.Store(false)
	if !an.hasFrame || fn == nil {
		return false
	}
	fn(an.frames[an.active])
	return true
}

func (an *bubbleAnimator) splash(strength float64) {
	an.send(animCommand{kind: animSplash, strength: strength}, true)
}

func (an *bubbleAnimator) panelOpened() { an.send(animCommand{kind: animPanelOpened}, true) }
func (an *bubbleAnimator) panelClosed() { an.send(animCommand{kind: animPanelClosed}, true) }

// snapImpact sloshes the water when the circle lands on a screen edge, the
// desktop equivalent of onSnapImpact on the phone.
func (an *bubbleAnimator) snapImpact(edgeDirection float64) {
	an.send(animCommand{kind: animSnap, edgeDirection: edgeDirection}, true)
}

// drag feeds the liquid the window movement's inertia in pixels and seconds.
// It does not wake the loop: a drag arrives at the pointer's rate, while the
// water only needs the frame cadence, and waking per move would burn CPU.
func (an *bubbleAnimator) drag(dx, dy, dt float64) {
	an.send(animCommand{kind: animDrag, dx: dx, dy: dy, dt: dt}, false)
}

// wake asks the loop to render now, e.g. after a state change.
func (an *bubbleAnimator) wake() {
	select {
	case an.wakeCh <- struct{}{}:
	default:
	}
}

func (an *bubbleAnimator) send(cmd animCommand, wake bool) {
	select {
	case an.cmds <- cmd:
	default:
		// The queue is full: a cosmetic command may be dropped, but the state
		// itself is read from the app each tick, so nothing important is lost.
	}
	if wake {
		an.wake()
	}
}

func (an *bubbleAnimator) state() bubbleFrameState {
	if an.readState == nil {
		return an.lastState
	}
	return an.readState()
}

func (an *bubbleAnimator) applyCommand(cmd animCommand) {
	switch cmd.kind {
	case animSplash:
		an.physics.splash(cmd.strength)
	case animPanelOpened:
		an.physics.drain()
	case animPanelClosed:
		an.physics.splash(0.82)
	case animDrag:
		an.physics.dragImpulse(cmd.dx, cmd.dy, cmd.dt)
	case animSnap:
		an.physics.snapImpact(cmd.edgeDirection)
	}
}

func (an *bubbleAnimator) run() {
	defer close(an.done)
	timer := time.NewTimer(0)
	defer timer.Stop()
	last := time.Now()
	for {
		select {
		case <-an.stopCh:
			return
		case cmd := <-an.cmds:
			an.applyCommand(cmd)
		case <-an.wakeCh:
		case <-timer.C:
		}
		// Apply everything else that queued up (a drag can enqueue many)
		// before rendering once.
		draining := true
		for draining {
			select {
			case next := <-an.cmds:
				an.applyCommand(next)
			default:
				draining = false
			}
		}
		now := time.Now()
		dt := now.Sub(last).Seconds()
		last = now
		interval := an.tick(dt)
		if !timer.Stop() {
			select {
			case <-timer.C:
			default:
			}
		}
		timer.Reset(interval)
	}
}

// tick advances one frame and returns the delay until the next one. While the
// window is hidden it only polls; the primed frame stays available so the first
// upload after ShowWindow always has content. The first visible tick after a
// pause (startup while hidden, a display change, a re-shown window) always asks
// for an upload, even if a stale pending redraw is still queued.
func (an *bubbleAnimator) tick(dt float64) time.Duration {
	if an.visible != nil && !an.visible() {
		an.wasVisible = false
		return bubbleHiddenInterval
	}
	resuming := !an.wasVisible
	an.wasVisible = true
	state := an.state()
	if !an.haveLast || state != an.lastState {
		an.lastState = state
		an.haveLast = true
		an.renderer = newBubbleRenderer(an.size, state.opts)
	}
	target := fillTargetForState(state.opts.State)
	if state.panelOpen {
		target = liquidDrainedFill
	}
	an.physics.setTargetFill(target)
	snap := an.physics.step(dt, calmFactorFor(state.opts, state.panelOpen))
	an.renderFrameInto(snap, an.advanceBreath(dt, state.opts))
	if resuming && an.post != nil {
		an.pending.Store(true)
		an.post()
	} else if an.pending.CompareAndSwap(false, true) && an.post != nil {
		an.post()
	}
	return frameInterval(state, snap, target)
}

// renderFrameInto rasterises into the back buffer and publishes it. The front
// buffer may still be uploading, so the two are never the same.
func (an *bubbleAnimator) renderFrameInto(snap liquidSnapshot, breathScale float64) {
	next := an.active ^ 1
	an.renderer.renderIntoPremultiplied(an.frames[next], snap, breathScale)
	an.mu.Lock()
	an.active = next
	an.hasFrame = true
	an.mu.Unlock()
}

func (an *bubbleAnimator) advanceBreath(dt float64, opts bubbleOptions) float64 {
	if opts.State == bubbleUnavailable {
		// Frozen while the server is out of reach: no breathing, no glow.
		return breathMin
	}
	an.breath += dt
	wave := 0.5 + 0.5*math.Cos(an.breath*liquidTwoPi/bubbleBreathPeriod)
	return breathMin + (1-breathMin)*wave
}

// calmFactorFor scales the wave pace like the phone: quieter while the panel is
// open, faster while the agent works, slowest when the server is gone.
func calmFactorFor(opts bubbleOptions, panelOpen bool) float64 {
	switch {
	case opts.State == bubbleUnavailable:
		return 0.25
	case panelOpen:
		return 0.55
	case opts.State == bubbleWorking, opts.State == bubbleControlling:
		return 1.25
	default:
		return 1
	}
}

// frameInterval picks the cadence: slow while idle and calm, full speed while
// the water is settling or the state wants attention.
func frameInterval(state bubbleFrameState, snap liquidSnapshot, target float64) time.Duration {
	idle := state.opts.State == bubbleReady &&
		!state.panelOpen &&
		!state.opts.Hover &&
		snap.RippleEnergy < 0.002 &&
		math.Abs(snap.TiltRadians) < 0.0005 &&
		math.Abs(snap.FillLevel-target) < 0.001
	if idle {
		return bubbleIdleInterval
	}
	return bubbleActiveInterval
}
