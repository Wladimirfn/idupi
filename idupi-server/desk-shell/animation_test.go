package main

import "testing"

func TestCalmFactorFor(t *testing.T) {
	cases := []struct {
		opts      bubbleOptions
		panelOpen bool
		want      float64
	}{
		{bubbleOptions{State: bubbleWorking}, false, 1.25},
		{bubbleOptions{State: bubbleControlling}, false, 1.25},
		{bubbleOptions{State: bubbleReady}, false, 1},
		{bubbleOptions{State: bubbleReady}, true, 0.55},
		{bubbleOptions{State: bubbleUnavailable}, false, 0.25},
	}
	for _, tc := range cases {
		if got := calmFactorFor(tc.opts, tc.panelOpen); !near(got, tc.want, liquidEpsilon) {
			t.Errorf("calmFactorFor(%d, %v) = %v, want %v", tc.opts.State, tc.panelOpen, got, tc.want)
		}
	}
}

func TestFrameIntervalIdleIsSlow(t *testing.T) {
	settled := liquidSnapshot{FillLevel: liquidCalmFill}
	idle := bubbleFrameState{opts: bubbleOptions{State: bubbleReady}}
	if got := frameInterval(idle, settled, liquidCalmFill); got != bubbleIdleInterval {
		t.Errorf("idle interval = %v, want %v", got, bubbleIdleInterval)
	}
	hovering := bubbleFrameState{opts: bubbleOptions{State: bubbleReady, Hover: true}}
	if got := frameInterval(hovering, settled, liquidCalmFill); got != bubbleActiveInterval {
		t.Errorf("hover interval = %v, want %v", got, bubbleActiveInterval)
	}
	working := bubbleFrameState{opts: bubbleOptions{State: bubbleWorking}}
	if got := frameInterval(working, settled, liquidActiveFill+0.03); got != bubbleActiveInterval {
		t.Errorf("working interval = %v, want %v", got, bubbleActiveInterval)
	}
	panel := bubbleFrameState{opts: bubbleOptions{State: bubbleReady}, panelOpen: true}
	if got := frameInterval(panel, settled, liquidDrainedFill); got != bubbleActiveInterval {
		t.Errorf("panel interval = %v, want %v", got, bubbleActiveInterval)
	}
	rippled := liquidSnapshot{FillLevel: liquidCalmFill, RippleEnergy: 0.2}
	if got := frameInterval(idle, rippled, liquidCalmFill); got != bubbleActiveInterval {
		t.Errorf("rippled interval = %v, want %v", got, bubbleActiveInterval)
	}
}

func TestAdvanceBreath(t *testing.T) {
	an := &bubbleAnimator{}
	if got := an.advanceBreath(0, bubbleOptions{}); !near(got, 1, liquidEpsilon) {
		t.Errorf("breath at t=0 = %v, want 1", got)
	}
	if got := an.advanceBreath(bubbleBreathPeriod/2, bubbleOptions{}); !near(got, breathMin, 1e-6) {
		t.Errorf("breath at half period = %v, want %v", got, breathMin)
	}
	an = &bubbleAnimator{}
	if got := an.advanceBreath(1, bubbleOptions{State: bubbleUnavailable}); got != breathMin {
		t.Errorf("unavailable breath = %v, want frozen at %v", got, breathMin)
	}
}

func TestAnimatorPrimesFrame(t *testing.T) {
	an := newBubbleAnimator(48, nil, nil, nil)
	var frame []byte
	if !an.withReadyFrame(func(f []byte) {
		frame = append([]byte(nil), f...)
	}) {
		t.Fatal("prime did not publish a frame")
	}
	if len(frame) != 48*48*4 {
		t.Fatalf("frame len = %d", len(frame))
	}
	if frame[3] != 0 {
		t.Errorf("corner alpha = %d, want 0", frame[3])
	}
}

func TestAnimatorTickCadence(t *testing.T) {
	visible := true
	state := bubbleFrameState{opts: bubbleOptions{State: bubbleReady}}
	an := newBubbleAnimator(32, nil, func() bool { return visible }, func() bubbleFrameState { return state })
	if got := an.tick(0.016); got != bubbleIdleInterval {
		t.Errorf("settled tick interval = %v, want %v", got, bubbleIdleInterval)
	}
	state = bubbleFrameState{opts: bubbleOptions{State: bubbleWorking}}
	if got := an.tick(0.016); got != bubbleActiveInterval {
		t.Errorf("working tick interval = %v, want %v", got, bubbleActiveInterval)
	}
	visible = false
	if got := an.tick(0.016); got != bubbleHiddenInterval {
		t.Errorf("hidden tick interval = %v, want %v", got, bubbleHiddenInterval)
	}
}

func TestAnimatorPublishesOnStartAndResumesAfterHidden(t *testing.T) {
	visible := true
	posts := 0
	state := bubbleFrameState{opts: bubbleOptions{State: bubbleReady}}
	an := newBubbleAnimator(32, func() { posts++ }, func() bool { return visible }, func() bubbleFrameState { return state })

	// The constructor primes the frame the first upload consumes.
	if !an.hasFrame {
		t.Fatal("constructor did not prime a frame")
	}
	if got := an.tick(0.016); got != bubbleIdleInterval {
		t.Errorf("first tick interval = %v, want %v", got, bubbleIdleInterval)
	}
	if posts != 1 {
		t.Fatalf("posts after the first visible tick = %d, want 1", posts)
	}

	// Hidden: poll only, but keep the frame so the upload after ShowWindow
	// always has content.
	visible = false
	if got := an.tick(0.016); got != bubbleHiddenInterval {
		t.Errorf("hidden interval = %v, want %v", got, bubbleHiddenInterval)
	}
	if posts != 1 {
		t.Errorf("hidden tick posted a frame (%d posts)", posts)
	}
	if !an.withReadyFrame(func([]byte) {}) {
		t.Fatal("animator lost its frame while hidden")
	}

	// Becoming visible must publish even when a stale redraw is still pending.
	visible = true
	an.pending.Store(true)
	an.tick(0.016)
	if posts != 2 {
		t.Fatalf("posts after resume = %d, want 2", posts)
	}
	if !an.withReadyFrame(func([]byte) {}) {
		t.Fatal("no frame available after resume")
	}
}

func TestAnimatorCommands(t *testing.T) {
	an := newBubbleAnimator(32, nil, nil, nil)
	an.applyCommand(animCommand{kind: animPanelOpened})
	if !near(an.physics.targetFillLevel(), liquidDrainedFill, liquidEpsilon) {
		t.Errorf("panel open target = %v, want %v", an.physics.targetFillLevel(), liquidDrainedFill)
	}
	an.applyCommand(animCommand{kind: animPanelClosed})
	if an.physics.snapshot().RippleEnergy < 0.8 {
		t.Errorf("panel close ripple = %v", an.physics.snapshot().RippleEnergy)
	}
	an.applyCommand(animCommand{kind: animDrag, dx: 2400, dt: 0.05})
	if an.physics.tiltVelocity == 0 {
		t.Error("drag command did not move the water")
	}
}

func TestAnimatorSplashNeverBlocks(t *testing.T) {
	an := newBubbleAnimator(32, nil, nil, nil)
	for i := 0; i < 64; i++ {
		an.splash(0.5)
	}
	// The bounded queue drops the overflow without deadlocking; the state the
	// next tick reads is authoritative, so nothing is lost that matters.
	if len(an.cmds) == 0 {
		t.Error("no splash command was queued")
	}
}
