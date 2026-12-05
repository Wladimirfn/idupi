package main

import "math"

// Liquid physics for the desk bubble: a pure Go port of the phone's
// BubbleLiquidPhysics (source of truth:
// app/src/main/java/com/idupi/app/data/phone/bubble/BubbleLiquidPhysics.kt).
//
// Waves advance continuously (they never reverse into a flat seesaw), while
// taps, edge snaps, drops and returning panels excite a damped harmonic
// oscillator that tilts the meniscus before it settles. The type owns no
// rendering and no time source, so every rule is exercised by unit tests with
// an explicit dt.
const (
	liquidCalmFill    = 0.47
	liquidActiveFill  = 0.56
	liquidDrainedFill = 0.18
	liquidMinFill     = 0.12
	liquidMaxFill     = 0.82

	liquidTwoPi = 2 * math.Pi

	liquidPrimaryRadPerSec   = 1.45
	liquidSecondaryRadPerSec = 1.05
	liquidAmbientRadPerSec   = 0.52

	liquidSloshStiffness = 26.0
	liquidSloshDamping   = 4.5
	liquidRippleDecay    = 2.8
	liquidFillGlide      = 6.5

	liquidMaxTiltRad    = 0.40
	liquidMaxTiltVel    = 4.2
	liquidMaxDragSpeed  = 2400.0
	liquidMaxStepSecond = 0.05
)

// liquidSnapshot is one immutable frame of the water state.
type liquidSnapshot struct {
	PrimaryPhase   float64
	SecondaryPhase float64
	AmbientPhase   float64
	FillLevel      float64
	TiltRadians    float64
	RippleEnergy   float64
}

// liquidPhysics advances the water clocks and the meniscus spring.
type liquidPhysics struct {
	primaryPhase   float64
	secondaryPhase float64
	ambientPhase   float64
	fillLevel      float64
	targetFill     float64
	tiltRadians    float64
	tiltVelocity   float64
	rippleEnergy   float64
}

func newLiquidPhysics(initialFill float64) *liquidPhysics {
	fill := clampRange(initialFill, liquidMinFill, liquidMaxFill)
	return &liquidPhysics{
		secondaryPhase: 1.9,
		ambientPhase:   0.6,
		fillLevel:      fill,
		targetFill:     fill,
	}
}

// setTargetFill sets the resting height the water glides towards.
func (p *liquidPhysics) setTargetFill(fill float64) {
	if math.IsNaN(fill) || math.IsInf(fill, 0) {
		return
	}
	p.targetFill = clampRange(fill, liquidMinFill, liquidMaxFill)
}

// setActivity picks the resting fill from what the agent is doing, mirroring
// BubbleLiquidFill.setActivity: a running turn sits slightly fuller than a
// waiting approval, and an idle bubble rests calm.
func (p *liquidPhysics) setActivity(pendingAlerts, working bool) {
	switch {
	case working:
		p.setTargetFill(liquidActiveFill + 0.03)
	case pendingAlerts:
		p.setTargetFill(liquidActiveFill)
	default:
		p.setTargetFill(liquidCalmFill)
	}
}

// splash excites a surface ripple and a small tilt nudge. strength is clamped
// to [0,1]; a zero or invalid strength does nothing.
func (p *liquidPhysics) splash(strength float64) {
	if math.IsNaN(strength) || math.IsInf(strength, 0) {
		return
	}
	clamped := clampRange(strength, 0, 1)
	p.rippleEnergy = clampRange(math.Max(p.rippleEnergy, clamped), 0, 1)
	nudge := -1.0
	if p.tiltRadians < 0 {
		nudge = 1.0
	}
	p.tiltVelocity = clampRange(p.tiltVelocity+nudge*clamped*1.15, -liquidMaxTiltVel, liquidMaxTiltVel)
}

// snapImpact is the gentle slosh when the bubble lands on a screen edge.
func (p *liquidPhysics) snapImpact(edgeDirection float64) {
	if math.IsNaN(edgeDirection) || math.IsInf(edgeDirection, 0) {
		return
	}
	sign := 0.0
	switch {
	case edgeDirection > 0:
		sign = 1
	case edgeDirection < 0:
		sign = -1
	}
	if sign != 0 {
		p.tiltVelocity = clampRange(p.tiltVelocity+sign*2.1, -liquidMaxTiltVel, liquidMaxTiltVel)
	}
	p.splash(0.55)
}

// dragImpulse injects liquid inertia while the owner drags the bubble.
func (p *liquidPhysics) dragImpulse(dxPx, dyPx, dtSeconds float64) {
	if !finite(dxPx) || !finite(dyPx) || !finite(dtSeconds) {
		return
	}
	dt := clampRange(dtSeconds, 0.004, 0.08)
	vx := clampRange(dxPx/dt, -liquidMaxDragSpeed, liquidMaxDragSpeed)
	vy := clampRange(dyPx/dt, -liquidMaxDragSpeed, liquidMaxDragSpeed)
	// Moving right pushes the water's inertia toward the left wall (positive tilt).
	p.tiltVelocity = clampRange(p.tiltVelocity+(-vx/liquidMaxDragSpeed)*1.45, -liquidMaxTiltVel, liquidMaxTiltVel)
	agitation := clampRange((math.Abs(vx)+math.Abs(vy)*0.65)/liquidMaxDragSpeed, 0, 1)
	p.rippleEnergy = clampRange(math.Max(p.rippleEnergy, agitation*0.72), 0, 1)
}

// step advances the wave clocks, the spring, the ripple decay and the fill
// glide by dtSeconds. calmFactor scales the wave pace: 0.55 while docked/quiet,
// 1.25 while the agent works.
func (p *liquidPhysics) step(dtSeconds, calmFactor float64) liquidSnapshot {
	if !finite(dtSeconds) || dtSeconds <= 0 {
		return p.snapshot()
	}
	dt := clampRange(dtSeconds, 0, liquidMaxStepSecond)
	pace := 1.0
	if finite(calmFactor) {
		pace = clampRange(calmFactor, 0.25, 1.5)
	}
	energyBoost := 1 + p.rippleEnergy*0.85
	p.primaryPhase = wrapAngle(p.primaryPhase + dt*liquidPrimaryRadPerSec*pace*energyBoost)
	p.secondaryPhase = wrapAngle(p.secondaryPhase - dt*liquidSecondaryRadPerSec*pace*(0.9+p.rippleEnergy*0.65))
	p.ambientPhase = wrapAngle(p.ambientPhase + dt*liquidAmbientRadPerSec*pace)

	// Damped harmonic spring for the meniscus tilt.
	accel := -liquidSloshStiffness*p.tiltRadians - liquidSloshDamping*p.tiltVelocity
	p.tiltVelocity = clampRange(p.tiltVelocity+accel*dt, -liquidMaxTiltVel, liquidMaxTiltVel)
	p.tiltRadians = clampRange(p.tiltRadians+p.tiltVelocity*dt, -liquidMaxTiltRad, liquidMaxTiltRad)
	if math.Abs(p.tiltRadians) < 0.0005 && math.Abs(p.tiltVelocity) < 0.0005 {
		p.tiltRadians = 0
		p.tiltVelocity = 0
	}

	// Exponential decay for the surface ripple, and the glide towards the target fill.
	p.rippleEnergy *= math.Exp(-liquidRippleDecay * dt)
	if p.rippleEnergy < 0.002 {
		p.rippleEnergy = 0
	}
	fillAlpha := 1 - math.Exp(-liquidFillGlide*dt)
	p.fillLevel = clampRange(p.fillLevel+(p.targetFill-p.fillLevel)*fillAlpha, liquidMinFill, liquidMaxFill)
	return p.snapshot()
}

// drain pours the water out while the panel opens (0.68 splash), matching
// BubbleLiquidFill.drainForOpen.
func (p *liquidPhysics) drain() {
	p.setTargetFill(liquidDrainedFill)
	p.splash(0.68)
}

// absorb restores the resting level with a soft ripple when the panel closes.
func (p *liquidPhysics) absorb(pendingAlerts, working bool) {
	p.setActivity(pendingAlerts, working)
	p.splash(0.82)
}

func (p *liquidPhysics) snapshot() liquidSnapshot {
	return liquidSnapshot{
		PrimaryPhase:   p.primaryPhase,
		SecondaryPhase: p.secondaryPhase,
		AmbientPhase:   p.ambientPhase,
		FillLevel:      p.fillLevel,
		TiltRadians:    p.tiltRadians,
		RippleEnergy:   p.rippleEnergy,
	}
}

// settled reports whether the surface is calm enough for the slow idle cadence.
func (p *liquidPhysics) settled() bool {
	return p.rippleEnergy < 0.002 &&
		math.Abs(p.tiltRadians) < 0.0005 &&
		math.Abs(p.tiltVelocity) < 0.0005 &&
		math.Abs(p.targetFill-p.fillLevel) < 0.001
}

func (p *liquidPhysics) targetFillLevel() float64 { return p.targetFill }

func wrapAngle(radians float64) float64 {
	angle := math.Mod(radians, liquidTwoPi)
	if angle < 0 {
		angle += liquidTwoPi
	}
	return angle
}

func finite(v float64) bool { return !math.IsNaN(v) && !math.IsInf(v, 0) }

func clampRange(v, lo, hi float64) float64 {
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}

// liquidSurfaceY samples the analytical wave inside the orb, matching
// BubbleWaveMath.surfaceY on the phone.
func liquidSurfaceY(normalizedX, baseY, tiltSlope, amplitude, phase, harmonicPhase float64) float64 {
	centered := normalizedX - 0.5
	primary := math.Sin(normalizedX*1.15*liquidTwoPi + phase)
	secondary := 0.34 * math.Cos(normalizedX*2.1*liquidTwoPi+harmonicPhase)
	return baseY + centered*tiltSlope + amplitude*(primary+secondary)
}
