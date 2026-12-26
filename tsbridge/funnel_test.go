package main

import (
	"bytes"
	"encoding/json"
	"strings"
	"testing"
)

func TestEmitPreservesStickyFunnelStatus(t *testing.T) {
	var buf bytes.Buffer
	origOut := outWriter
	outWriter = &buf
	defer func() {
		outWriter = origOut
		outMu.Lock()
		last = ""
		outMu.Unlock()
		funnelMu.Lock()
		funnelState = ""
		funnelReason = ""
		lastBase = status{}
		hasLastBase = false
		funnelMu.Unlock()
	}()

	outMu.Lock()
	last = ""
	outMu.Unlock()
	funnelMu.Lock()
	funnelState = ""
	funnelReason = ""
	lastBase = status{}
	hasLastBase = false
	funnelMu.Unlock()

	emit(status{State: "Running", IP: "100.64.0.1", DNSName: "phone.tailnet.ts.net"})
	setFunnelStatus("error", "HTTPS must be enabled in the admin console")
	// Subsequent periodic status tick without Funnel set must keep funnel=error and reason.
	emit(status{State: "Running", IP: "100.64.0.1", DNSName: "phone.tailnet.ts.net", Online: 2})
	setFunnelStatus("on", "")
	emit(status{State: "Running", IP: "100.64.0.1", DNSName: "phone.tailnet.ts.net", Online: 3})

	lines := strings.Split(strings.TrimSpace(buf.String()), "\n")
	if len(lines) != 5 {
		t.Fatalf("expected 5 emitted status lines, got %d:\n%s", len(lines), buf.String())
	}

	var s2, s3, s4, s5 status
	if err := json.Unmarshal([]byte(lines[1]), &s2); err != nil {
		t.Fatal(err)
	}
	if s2.Funnel != "error" || !strings.Contains(s2.FunnelReason, "HTTPS must be enabled") {
		t.Fatalf("line 2 = %+v", s2)
	}
	if err := json.Unmarshal([]byte(lines[2]), &s3); err != nil {
		t.Fatal(err)
	}
	if s3.Funnel != "error" || s3.Online != 2 || s3.FunnelReason != s2.FunnelReason {
		t.Fatalf("line 3 lost sticky funnel error: %+v", s3)
	}
	if err := json.Unmarshal([]byte(lines[3]), &s4); err != nil {
		t.Fatal(err)
	}
	if s4.Funnel != "on" || s4.FunnelReason != "" {
		t.Fatalf("line 4 = %+v", s4)
	}
	if err := json.Unmarshal([]byte(lines[4]), &s5); err != nil {
		t.Fatal(err)
	}
	if s5.Funnel != "on" || s5.Online != 3 {
		t.Fatalf("line 5 lost sticky funnel=on: %+v", s5)
	}
}
