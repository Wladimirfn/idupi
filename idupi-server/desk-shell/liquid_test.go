package main

import (
	"math"
	"testing"
)

const liquidEpsilon = 1e-6

func near(a, b, eps float64) bool { return math.Abs(a-b) <= eps }

func TestLiquidInitialState(t *testing.T) {
	p := newLiquidPhysics(liquidCalmFill)
	s := p.snapshot()
	if !near(s.FillLevel, 0.47, liquidEpsilon) || !near(s.PrimaryPhase, 0, liquidEpsilon) ||
		!near(s.SecondaryPhase, 1.9, liquidEpsilon) || !near(s.AmbientPhase, 0.6, liquidEpsilon) {
		t.Fatalf("initial snapshot = %+v", s)
	}
	if !near(p.targetFillLevel(), 0.47, liquidEpsilon) {
		t.Fatalf("target fill = %v", p.targetFillLevel())
	}
}

func TestLiquidInitialFillClamped(t *testing.T) {
	if got := newLiquidPhysics(4).snapshot().FillLevel; !near(got, liquidMaxFill, liquidEpsilon) {
		t.Errorf("high fill = %v, want %v", got, liquidMaxFill)
	}
	if got := newLiquidPhysics(-3).snapshot().FillLevel; !near(got, liquidMinFill, liquidEpsilon) {
		t.Errorf("low fill = %v, want %v", got, liquidMinFill)
	}
}

func TestLiquidSetTargetFillClampsAndIgnoresInvalid(t *testing.T) {
	p := newLiquidPhysics(0.47)
	p.setTargetFill(9)
	if !near(p.targetFillLevel(), liquidMaxFill, liquidEpsilon) {
		t.Errorf("target after 9 = %v", p.targetFillLevel())
	}
	p.setTargetFill(-1)
	if !near(p.targetFillLevel(), liquidMinFill, liquidEpsilon) {
		t.Errorf("target after -1 = %v", p.targetFillLevel())
	}
	p.setTargetFill(math.NaN())
	if !near(p.targetFillLevel(), liquidMinFill, liquidEpsilon) {
		t.Errorf("NaN changed the target to %v", p.targetFillLevel())
	}
}

func TestLiquidStepAdvancesPhases(t *testing.T) {
	p := newLiquidPhysics(0.47)
	s := p.step(0.05, 1)
	if !near(s.PrimaryPhase, 0.05*1.45, liquidEpsilon) {
		t.Errorf("primary = %v, want %v", s.PrimaryPhase, 0.05*1.45)
	}
	if !near(s.SecondaryPhase, 1.9-0.05*1.05*0.9, liquidEpsilon) {
		t.Errorf("secondary = %v", s.SecondaryPhase)
	}
	if !near(s.AmbientPhase, 0.6+0.05*0.52, liquidEpsilon) {
		t.Errorf("ambient = %v", s.AmbientPhase)
	}
}

func TestLiquidCalmFactorScalesPace(t *testing.T) {
	p := newLiquidPhysics(0.47)
	s := p.step(0.05, 1.25)
	if !near(s.PrimaryPhase, 0.05*1.45*1.25, liquidEpsilon) {
		t.Errorf("primary = %v, want %v", s.PrimaryPhase, 0.05*1.45*1.25)
	}
	if !near(s.SecondaryPhase, 1.9-0.05*1.05*1.25*0.9, liquidEpsilon) {
		t.Errorf("secondary = %v", s.SecondaryPhase)
	}
	if !near(s.AmbientPhase, 0.6+0.05*0.52*1.25, liquidEpsilon) {
		t.Errorf("ambient = %v", s.AmbientPhase)
	}
}

func TestLiquidCalmFactorClamped(t *testing.T) {
	fast := newLiquidPhysics(0.47)
	slow := newLiquidPhysics(0.47)
	a := fast.step(0.05, 10) // clamps to 1.5
	b := slow.step(0.05, 0)  // clamps to 0.25
	if !near(a.PrimaryPhase, 0.05*1.45*1.5, liquidEpsilon) {
		t.Errorf("fast primary = %v", a.PrimaryPhase)
	}
	if !near(b.PrimaryPhase, 0.05*1.45*0.25, liquidEpsilon) {
		t.Errorf("slow primary = %v", b.PrimaryPhase)
	}
}

func TestLiquidStepClampsDT(t *testing.T) {
	a := newLiquidPhysics(0.47)
	b := newLiquidPhysics(0.47)
	long := a.step(10, 1)    // clamps to 50 ms
	exact := b.step(0.05, 1) // exactly 50 ms
	if !near(long.PrimaryPhase, exact.PrimaryPhase, liquidEpsilon) {
		t.Errorf("long dt primary = %v, want %v", long.PrimaryPhase, exact.PrimaryPhase)
	}
	if !near(long.FillLevel, exact.FillLevel, liquidEpsilon) {
		t.Errorf("long dt fill = %v, want %v", long.FillLevel, exact.FillLevel)
	}
}

func TestLiquidStepIgnoresNonPositiveDT(t *testing.T) {
	p := newLiquidPhysics(0.47)
	before := p.snapshot()
	for _, dt := range []float64{0, -1, math.NaN(), math.Inf(1)} {
		after := p.step(dt, 1)
		if after != before {
			t.Fatalf("step(%v) changed the snapshot: %+v -> %+v", dt, before, after)
		}
	}
}

func TestLiquidFillGlide(t *testing.T) {
	p := newLiquidPhysics(0.47)
	p.setTargetFill(0.82)
	first := p.step(0.05, 1)
	want := 0.47 + (0.82-0.47)*(1-math.Exp(-6.5*0.05))
	if !near(first.FillLevel, want, liquidEpsilon) {
		t.Fatalf("fill after one step = %v, want %v", first.FillLevel, want)
	}
	if first.FillLevel <= 0.47 || first.FillLevel >= 0.82 {
		t.Fatalf("fill did not glide: %v", first.FillLevel)
	}
	for i := 0; i < 400; i++ {
		p.step(0.05, 1)
	}
	if got := p.snapshot().FillLevel; !near(got, 0.82, 1e-3) {
		t.Errorf("fill did not approach the target: %v", got)
	}
}

func TestLiquidSplashExcitesRippleAndTilt(t *testing.T) {
	p := newLiquidPhysics(0.47)
	p.splash(0.8)
	s := p.snapshot()
	if !near(s.RippleEnergy, 0.8, liquidEpsilon) {
		t.Errorf("ripple = %v, want 0.8", s.RippleEnergy)
	}
	if !near(p.tiltVelocity, -0.8*1.15, liquidEpsilon) {
		t.Errorf("tilt velocity = %v, want %v", p.tiltVelocity, -0.8*1.15)
	}
	p.splash(2) // clamps
	if p.snapshot().RippleEnergy > 1 {
		t.Errorf("splash(2) ripple = %v", p.snapshot().RippleEnergy)
	}
}

func TestLiquidSplashIgnoresInvalid(t *testing.T) {
	p := newLiquidPhysics(0.47)
	p.splash(math.NaN())
	p.splash(math.Inf(-1))
	if p.snapshot().RippleEnergy != 0 || p.tiltVelocity != 0 {
		t.Fatalf("invalid splash changed state: %+v", p.snapshot())
	}
}

func TestLiquidRippleDecaysToZero(t *testing.T) {
	p := newLiquidPhysics(0.47)
	p.splash(1)
	for i := 0; i < 200; i++ {
		p.step(0.05, 1)
	}
	if got := p.snapshot().RippleEnergy; got != 0 {
		t.Errorf("ripple = %v, want 0", got)
	}
}

func TestLiquidTiltSpringSettles(t *testing.T) {
	p := newLiquidPhysics(0.47)
	p.splash(0.9)
	var peak float64
	for i := 0; i < 400; i++ {
		s := p.step(0.05, 1)
		peak = math.Max(peak, math.Abs(s.TiltRadians))
	}
	if peak < 0.01 {
		t.Errorf("tilt never moved: peak %v", peak)
	}
	if peak > liquidMaxTiltRad+1e-9 {
		t.Errorf("tilt exceeded the clamp: %v", peak)
	}
	s := p.snapshot()
	if s.TiltRadians != 0 || p.tiltVelocity != 0 {
		t.Errorf("tilt did not settle: %+v", s)
	}
}

func TestLiquidDrainAndAbsorb(t *testing.T) {
	p := newLiquidPhysics(0.47)
	p.drain()
	if !near(p.targetFillLevel(), liquidDrainedFill, liquidEpsilon) {
		t.Errorf("drain target = %v", p.targetFillLevel())
	}
	if !near(p.snapshot().RippleEnergy, 0.68, liquidEpsilon) {
		t.Errorf("drain ripple = %v", p.snapshot().RippleEnergy)
	}

	p.absorb(true, false)
	if !near(p.targetFillLevel(), liquidActiveFill, liquidEpsilon) {
		t.Errorf("absorb pending target = %v", p.targetFillLevel())
	}
	if !near(p.snapshot().RippleEnergy, 0.82, liquidEpsilon) {
		t.Errorf("absorb ripple = %v", p.snapshot().RippleEnergy)
	}
}

func TestLiquidSetActivity(t *testing.T) {
	cases := []struct {
		pending, working bool
		want             float64
	}{
		{false, true, liquidActiveFill + 0.03},
		{true, false, liquidActiveFill},
		{false, false, liquidCalmFill},
	}
	for _, tc := range cases {
		p := newLiquidPhysics(0.2)
		p.setActivity(tc.pending, tc.working)
		if !near(p.targetFillLevel(), tc.want, liquidEpsilon) {
			t.Errorf("setActivity(%v,%v) target = %v, want %v", tc.pending, tc.working, p.targetFillLevel(), tc.want)
		}
	}
}

func TestLiquidDragImpulse(t *testing.T) {
	p := newLiquidPhysics(0.47)
	p.dragImpulse(2400, 0, 0.05)
	if !near(p.tiltVelocity, -1.45, liquidEpsilon) {
		t.Errorf("tilt velocity = %v, want -1.45", p.tiltVelocity)
	}
	if !near(p.snapshot().RippleEnergy, 0.72, liquidEpsilon) {
		t.Errorf("ripple = %v, want 0.72", p.snapshot().RippleEnergy)
	}
	p.dragImpulse(math.NaN(), 0, 0.05)
	if !near(p.tiltVelocity, -1.45, liquidEpsilon) {
		t.Errorf("invalid drag changed tilt to %v", p.tiltVelocity)
	}
}

func TestLiquidSnapImpact(t *testing.T) {
	p := newLiquidPhysics(0.47)
	p.snapImpact(1)
	if p.tiltVelocity <= 0 {
		t.Errorf("right snap should tilt positively first, velocity = %v", p.tiltVelocity)
	}
	if p.snapshot().RippleEnergy < 0.5 {
		t.Errorf("snap ripple = %v", p.snapshot().RippleEnergy)
	}
}

func TestLiquidSettled(t *testing.T) {
	p := newLiquidPhysics(0.47)
	if !p.settled() {
		t.Fatal("a fresh physics should be settled")
	}
	p.splash(0.4)
	if p.settled() {
		t.Fatal("a splashed physics is not settled")
	}
}

func TestLiquidSurfaceY(t *testing.T) {
	// A flat base with no tilt or amplitude is constant.
	for _, nx := range []float64{0, 0.25, 0.5, 1} {
		if got := liquidSurfaceY(nx, 100, 0, 0, 0, 0); got != 100 {
			t.Errorf("flat surface at %v = %v", nx, got)
		}
	}
	// The tilt term is linear across the surface and centred at nx=0.5.
	if got := liquidSurfaceY(0, 100, 10, 0, 0, 0); !near(got, 95, liquidEpsilon) {
		t.Errorf("tilted left edge = %v, want 95", got)
	}
	if got := liquidSurfaceY(1, 100, 10, 0, 0, 0); !near(got, 105, liquidEpsilon) {
		t.Errorf("tilted right edge = %v, want 105", got)
	}
	if got := liquidSurfaceY(0.5, 100, 10, 0, 0, 0); !near(got, 100, liquidEpsilon) {
		t.Errorf("tilted centre = %v, want 100", got)
	}
	// Amplitude bends the surface away from the flat base, bounded by the wave terms.
	wave := liquidSurfaceY(0.5, 100, 0, 4, 0, 0)
	if wave == 100 || math.Abs(wave-100) > 4*1.34 {
		t.Errorf("wave at centre = %v", wave)
	}
}
