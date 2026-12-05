//go:build windows

package main

import "testing"

// The bubble's state priority is product logic: an approval outranks work, and
// a lost server outranks both. The badge is forced on while an approval waits.
func TestBubbleOptionsStatePriority(t *testing.T) {
	a := &app{}

	a.status = serverUnknown
	if got := a.bubbleOptionsLocked(); got.State != bubbleReady {
		t.Errorf("unknown server state = %d, want ready", got.State)
	}

	a.status = serverOnline
	a.working = true
	if got := a.bubbleOptionsLocked(); got.State != bubbleWorking {
		t.Errorf("working state = %d", got.State)
	}

	a.approvals = map[string]struct{}{"dap-0123456789ab": {}}
	got := a.bubbleOptionsLocked()
	if got.State != bubbleNeedsYou {
		t.Errorf("approval state = %d, want needs-you", got.State)
	}
	if got.Unread < 1 {
		t.Errorf("pending approval should force the badge, unread = %d", got.Unread)
	}

	// The agent driving the PC outranks both the working and the approval state.
	a.controlling = true
	if got := a.bubbleOptionsLocked(); got.State != bubbleControlling {
		t.Errorf("controlling state = %d, want controlling", got.State)
	}

	a.status = serverOffline
	if got := a.bubbleOptionsLocked(); got.State != bubbleUnavailable {
		t.Errorf("offline state = %d, want unavailable (outranks controlling)", got.State)
	}
	a.controlling = false

	a.status = serverUnauthorized
	if got := a.bubbleOptionsLocked(); got.State != bubbleUnavailable {
		t.Errorf("unauthorized state = %d, want unavailable", got.State)
	}
}

func TestSetControllingFeedsTheBubbleState(t *testing.T) {
	a := &app{status: serverOnline}
	a.setControlling(true)
	if got := a.bubbleOptionsLocked(); got.State != bubbleControlling {
		t.Errorf("setControlling(true) state = %d, want controlling", got.State)
	}
	a.setControlling(false)
	if got := a.bubbleOptionsLocked(); got.State != bubbleReady {
		t.Errorf("setControlling(false) state = %d, want ready", got.State)
	}
}

func TestBubbleOptionsTrustAndFlash(t *testing.T) {
	a := &app{status: serverOnline, trust: true, flash: flashUploading}
	got := a.bubbleOptionsLocked()
	if !got.Trust {
		t.Error("trust flag was dropped")
	}
	if got.Flash != flashUploading {
		t.Errorf("flash = %d", got.Flash)
	}
	if ringColorFor(got) != colAmber {
		t.Error("uploading flash should colour the ring amber")
	}
}

func TestApplyDeskSignalTracksApprovalsAndTurns(t *testing.T) {
	a := &app{}
	a.applyDeskSignal(deskSignal{Kind: deskSignalTurn, Working: true})
	if !a.working {
		t.Error("turn signal did not mark the agent working")
	}
	a.applyDeskSignal(deskSignal{Kind: deskSignalApprovalPending, ApprovalID: "dap-1"})
	if len(a.approvals) != 1 {
		t.Fatalf("approvals = %v", a.approvals)
	}
	a.applyDeskSignal(deskSignal{Kind: deskSignalApprovalResolved, ApprovalID: "dap-1"})
	if len(a.approvals) != 0 {
		t.Fatalf("approvals after resolve = %v", a.approvals)
	}
	a.applyDeskSignal(deskSignal{Kind: deskSignalTurn, Working: false})
	if a.working {
		t.Error("finished turn did not clear the working flag")
	}
	a.applyDeskSignal(deskSignal{Kind: deskSignalTrust, TrustEnabled: true})
	if !a.trust {
		t.Error("trust signal was ignored")
	}
}

func TestSetPendingApprovalsReplaces(t *testing.T) {
	a := &app{approvals: map[string]struct{}{"dap-old": {}}}
	a.setPendingApprovals([]string{"dap-a", "dap-b"})
	if len(a.approvals) != 2 {
		t.Fatalf("approvals = %v", a.approvals)
	}
	if _, ok := a.approvals["dap-old"]; ok {
		t.Error("stale approval survived the authoritative sync")
	}
}
