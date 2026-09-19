package tsengine

import (
	"errors"
	"net"
	"strings"
	"testing"

	"tailscale.com/net/netmon"
)

const sampleSnapshot = `{
  "default": "wlan0",
  "interfaces": [
    {"name": "lo", "index": 1, "mtu": 65536, "up": true, "loopback": true,
     "pointToPoint": false, "multicast": false, "addrs": ["127.0.0.1/8", "::1/128"]},
    {"name": "wlan0", "index": 3, "mtu": 1500, "up": true, "loopback": false,
     "pointToPoint": false, "multicast": true,
     "addrs": ["192.0.2.5/24", "fe80::1%wlan0/64", "2001:db8::5/64"]},
    {"name": "tun0", "index": 9, "mtu": 1280, "up": true, "loopback": false,
     "pointToPoint": true, "multicast": false, "addrs": ["100.64.0.2/32"]},
    {"name": "dummy0", "index": 4, "mtu": 1500, "up": false, "loopback": false,
     "pointToPoint": false, "multicast": false, "addrs": []}
  ]
}`

func TestParseNetworkSnapshot(t *testing.T) {
	snap, err := parseNetworkSnapshot(sampleSnapshot)
	if err != nil {
		t.Fatal(err)
	}
	if snap.Default != "wlan0" {
		t.Fatalf("default = %q", snap.Default)
	}
	ifs, err := snap.interfaces()
	if err != nil {
		t.Fatal(err)
	}
	if len(ifs) != 4 {
		t.Fatalf("got %d interfaces, want 4", len(ifs))
	}

	byName := map[string]netmon.Interface{}
	for _, i := range ifs {
		byName[i.Name] = i
	}
	if !byName["lo"].IsLoopback() || !byName["lo"].IsUp() {
		t.Error("lo should be an up loopback")
	}
	wlan := byName["wlan0"]
	if !wlan.IsUp() || wlan.IsLoopback() || wlan.Index != 3 || wlan.MTU != 1500 {
		t.Errorf("wlan0 = %+v", wlan.Interface)
	}
	if wlan.Flags&net.FlagPointToPoint != 0 || wlan.Flags&net.FlagBroadcast == 0 {
		t.Errorf("wlan0 flags = %v", wlan.Flags)
	}
	if byName["tun0"].Flags&net.FlagPointToPoint == 0 {
		t.Error("tun0 should be point to point")
	}
	if byName["dummy0"].IsUp() {
		t.Error("dummy0 should be down")
	}

	addrs, err := wlan.Addrs()
	if err != nil {
		t.Fatal(err)
	}
	var got []string
	for _, a := range addrs {
		got = append(got, a.String())
	}
	want := []string{"192.0.2.5/24", "fe80::1/64", "2001:db8::5/64"}
	if strings.Join(got, " ") != strings.Join(want, " ") {
		t.Errorf("wlan0 addresses = %v, want %v (the zone suffix must be dropped)", got, want)
	}
}

func TestParseNetworkSnapshotRejectsBadInput(t *testing.T) {
	if _, err := parseNetworkSnapshot("not json"); err == nil {
		t.Error("invalid JSON must be rejected")
	}
	cases := map[string]string{
		"no name":     `{"interfaces": [{"index": 1, "addrs": []}]}`,
		"bad address": `{"interfaces": [{"name": "x", "addrs": ["not-an-address"]}]}`,
		"no prefix":   `{"interfaces": [{"name": "x", "addrs": ["192.0.2.5"]}]}`,
	}
	for name, raw := range cases {
		snap, err := parseNetworkSnapshot(raw)
		if err != nil {
			t.Fatalf("%s: parse: %v", name, err)
		}
		if _, err := snap.interfaces(); err == nil {
			t.Errorf("%s: must be rejected", name)
		}
	}
}

func TestStripZone(t *testing.T) {
	for in, want := range map[string]string{
		"fe80::1%wlan0/64": "fe80::1/64",
		"fe80::1%wlan0":    "fe80::1",
		"192.0.2.5/24":     "192.0.2.5/24",
		"2001:db8::5/64":   "2001:db8::5/64",
	} {
		if got := stripZone(in); got != want {
			t.Errorf("stripZone(%q) = %q, want %q", in, got, want)
		}
	}
}

type fakeNetworkSource struct {
	raw string
	err error
}

func (f fakeNetworkSource) Interfaces() (string, error) { return f.raw, f.err }

func TestNetworkSourceIsWhatTheMonitorSees(t *testing.T) {
	e := NewEngine(newMemStore(), newRecorder())
	t.Cleanup(func() { e.SetNetworkSource(nil) })

	e.SetNetworkSource(fakeNetworkSource{raw: sampleSnapshot})
	list, err := netmon.GetInterfaceList()
	if err != nil {
		t.Fatal(err)
	}
	if len(list) != 4 || list[1].Name != "wlan0" {
		t.Fatalf("monitor saw %d interfaces, first two %q %q", len(list), list[0].Name, list[1].Name)
	}

	// A failing source surfaces its error rather than an empty list.
	e.SetNetworkSource(fakeNetworkSource{err: errors.New("no permission")})
	if _, err := netmon.GetInterfaceList(); err == nil {
		t.Error("a source error must reach the caller")
	}

	// Removing the source restores the library's own lookup.
	e.SetNetworkSource(nil)
	if list, err := netmon.GetInterfaceList(); err != nil || len(list) == 0 {
		t.Errorf("after removal: %d interfaces, err %v", len(list), err)
	}
}
