package tsengine

import (
	"errors"
	"io"
	"net"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"testing"
	"time"

	"tailscale.com/ipn"
	"tailscale.com/net/netns"
	"tailscale.com/tailcfg"
	"tailscale.com/tstest/integration"
	"tailscale.com/tstest/integration/testcontrol"
	"tailscale.com/types/logger"
)

// --- fakes -------------------------------------------------------------------

type memStore struct {
	mu sync.Mutex
	m  map[string][]byte
}

func newMemStore() *memStore { return &memStore{m: map[string][]byte{}} }

func (s *memStore) Load(k string) ([]byte, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]byte(nil), s.m[k]...), nil
}

func (s *memStore) Save(k string, v []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(v) == 0 {
		delete(s.m, k)
		return nil
	}
	s.m[k] = append([]byte(nil), v...)
	return nil
}

func (s *memStore) keys() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]string, 0, len(s.m))
	for k := range s.m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

type recorder struct {
	mu      sync.Mutex
	seen    []string
	details []string
	urls    []string
	stateCh chan string
	urlCh   chan string
}

func newRecorder() *recorder {
	return &recorder{stateCh: make(chan string, 256), urlCh: make(chan string, 16)}
}

func (r *recorder) OnState(state, detail string) {
	r.mu.Lock()
	r.seen = append(r.seen, state)
	if detail != "" {
		r.details = append(r.details, detail)
	}
	r.mu.Unlock()
	select {
	case r.stateCh <- state:
	default:
	}
}

func (r *recorder) OnAuthURL(u string) {
	r.mu.Lock()
	r.urls = append(r.urls, u)
	r.mu.Unlock()
	select {
	case r.urlCh <- u:
	default:
	}
}

func (r *recorder) sequence() string {
	r.mu.Lock()
	defer r.mu.Unlock()
	return strings.Join(r.seen, " > ")
}

func (r *recorder) urlCount() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return len(r.urls)
}

func (r *recorder) waitState(t *testing.T, want string, d time.Duration) {
	t.Helper()
	deadline := time.After(d)
	for {
		select {
		case s := <-r.stateCh:
			if s == want {
				return
			}
		case <-deadline:
			t.Fatalf("timed out waiting for state %q; saw: %s", want, r.sequence())
		}
	}
}

func (r *recorder) waitURL(t *testing.T, d time.Duration) string {
	t.Helper()
	select {
	case u := <-r.urlCh:
		return u
	case <-time.After(d):
		t.Fatalf("timed out waiting for a sign-in address; saw: %s", r.sequence())
		return ""
	}
}

// --- harness -----------------------------------------------------------------

func startControl(t *testing.T, mutate func(*testcontrol.Server)) (string, *testcontrol.Server) {
	t.Helper()
	netns.SetEnabled(false)
	t.Cleanup(func() { netns.SetEnabled(true) })

	derpMap := integration.RunDERPAndSTUN(t, logger.Discard, "127.0.0.1")
	control := &testcontrol.Server{
		DERPMap:        derpMap,
		DNSConfig:      &tailcfg.DNSConfig{Proxied: true},
		MagicDNSDomain: "net.example",
		Logf:           logger.Discard,
	}
	if mutate != nil {
		mutate(control)
	}
	control.HTTPTestServer = httptest.NewUnstartedServer(control)
	control.HTTPTestServer.Start()
	t.Cleanup(control.HTTPTestServer.Close)
	return control.HTTPTestServer.URL, control
}

func scratch(t *testing.T) string {
	t.Helper()
	return filepath.Join(t.TempDir(), "engine", "scratch")
}

func newNode(t *testing.T, url, hostname, key string, store *memStore) (*Engine, *recorder, *Config) {
	t.Helper()
	rec := newRecorder()
	e := NewEngine(store, rec)
	cfg := &Config{Dir: scratch(t), Hostname: hostname, ControlURL: url, AuthKey: key}
	t.Cleanup(e.Stop)
	return e, rec, cfg
}

// --- unit tests --------------------------------------------------------------

func TestStoreAdapterContract(t *testing.T) {
	s := newMemStore()
	a := storeAdapter{s}

	if _, err := a.ReadState("k"); !errors.Is(err, ipn.ErrStateNotExist) {
		t.Fatalf("absent key: want ErrStateNotExist, got %v", err)
	}
	if err := a.WriteState("k", []byte("v")); err != nil {
		t.Fatal(err)
	}
	if got, err := a.ReadState("k"); err != nil || string(got) != "v" {
		t.Fatalf("read back: %q, %v", got, err)
	}
	if err := a.WriteState("k", nil); err != nil {
		t.Fatal(err)
	}
	if _, err := a.ReadState("k"); !errors.Is(err, ipn.ErrStateNotExist) {
		t.Fatalf("after delete: want ErrStateNotExist, got %v", err)
	}
}

func TestValidateConfig(t *testing.T) {
	ok := Config{Dir: "/data/user/0/app/files/engine", Hostname: "phone"}
	cases := []struct {
		name string
		mut  func(*Config)
		bad  bool
	}{
		{"valid", func(*Config) {}, false},
		{"valid control", func(c *Config) { c.ControlURL = "https://control.example" }, false},
		{"relative dir", func(c *Config) { c.Dir = "engine" }, true},
		{"root dir", func(c *Config) { c.Dir = "/" }, true},
		{"shallow dir", func(c *Config) { c.Dir = "/tmp" }, true},
		{"empty dir", func(c *Config) { c.Dir = "" }, true},
		{"uppercase host", func(c *Config) { c.Hostname = "Phone" }, true},
		{"empty host", func(c *Config) { c.Hostname = "" }, true},
		{"host with dot", func(c *Config) { c.Hostname = "a.b" }, true},
		{"host too long", func(c *Config) { c.Hostname = strings.Repeat("a", 64) }, true},
		{"control not a url", func(c *Config) { c.ControlURL = "control" }, true},
		{"control wrong scheme", func(c *Config) { c.ControlURL = "ftp://control.example" }, true},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			c := ok
			tc.mut(&c)
			err := validateConfig(&c)
			if tc.bad && err == nil {
				t.Fatal("expected an error")
			}
			if !tc.bad && err != nil {
				t.Fatalf("unexpected error: %v", err)
			}
		})
	}
	if validateConfig(nil) == nil {
		t.Fatal("nil config must be rejected")
	}
}

func TestMapState(t *testing.T) {
	cases := []struct {
		in      ipn.State
		haveKey bool
		want    string
	}{
		{ipn.Running, false, StateConnected},
		{ipn.Starting, false, StateConnecting},
		{ipn.NeedsMachineAuth, false, StateNeedsApproval},
		{ipn.NeedsLogin, false, StateNeedsLogin},
		{ipn.NeedsLogin, true, StateStarting},
		{ipn.Stopped, false, StateStopped},
		{ipn.NoState, false, StateStarting},
	}
	for _, c := range cases {
		if got := mapState(c.in, c.haveKey); got != c.want {
			t.Errorf("mapState(%v, %v) = %q, want %q", c.in, c.haveKey, got, c.want)
		}
	}
}

func TestStateOfRoundTrips(t *testing.T) {
	for _, s := range []ipn.State{ipn.NeedsLogin, ipn.NeedsMachineAuth, ipn.Stopped, ipn.Starting, ipn.Running} {
		if got := stateOf(s.String()); got != s {
			t.Errorf("stateOf(%q) = %v, want %v", s.String(), got, s)
		}
	}
	if stateOf("nonsense") != ipn.NoState {
		t.Error("unknown state name must map to NoState")
	}
}

func TestWipeRefusesUnsafePaths(t *testing.T) {
	for _, p := range []string{"", "/", "/tmp", "relative/dir"} {
		if err := wipeScratchDir(p); err == nil {
			t.Errorf("wipeScratchDir(%q) must refuse", p)
		}
	}
}

func TestForwardValidation(t *testing.T) {
	e := NewEngine(newMemStore(), newRecorder())
	if _, err := e.Forward("x", "host:80", 0); err == nil {
		t.Fatal("forward on a stopped engine must fail")
	}
	for _, remote := range []string{"", "nohost", ":80", "host:0", "host:99999", "host:abc"} {
		if _, err := e.Forward("x", remote, 0); err == nil {
			t.Errorf("destination %q must be rejected", remote)
		}
	}
}

// --- end-to-end against a local fake control server ---------------------------

func TestInteractiveSignInPersistsOnlyThroughStore(t *testing.T) {
	url, control := startControl(t, func(c *testcontrol.Server) { c.RequireAuth = true })
	store := newMemStore()
	e, rec, cfg := newNode(t, url, "phone", "", store)

	if err := e.Start(cfg); err != nil {
		t.Fatal(err)
	}
	authURL := rec.waitURL(t, 30*time.Second)
	if !strings.HasPrefix(authURL, url) {
		t.Fatalf("sign-in address %q does not point at the control server", authURL)
	}
	rec.waitState(t, StateNeedsLogin, 10*time.Second)

	if !control.CompleteAuth(authURL) {
		t.Fatal("control server did not recognise the sign-in address")
	}
	rec.waitState(t, StateConnected, 60*time.Second)

	st, err := e.Status()
	if err != nil {
		t.Fatal(err)
	}
	if st.State != StateConnected || st.IPv4 == "" {
		t.Fatalf("status after sign-in: %+v", st)
	}

	// Everything durable went through the store; nothing was written as a
	// plaintext state file in the scratch directory.
	if len(store.keys()) == 0 {
		t.Fatal("node persisted nothing to the store")
	}
	if _, err := os.Stat(filepath.Join(cfg.Dir, "tailscaled.state")); err == nil {
		t.Fatal("node wrote a plaintext state file to the scratch directory")
	}

	e.Stop()
	if _, err := os.Stat(cfg.Dir); !os.IsNotExist(err) {
		t.Fatalf("scratch directory survived Stop: %v", err)
	}

	// A fresh engine over the same store reconnects with no second sign-in.
	e2, rec2, cfg2 := newNode(t, url, "phone", "", store)
	if err := e2.Start(cfg2); err != nil {
		t.Fatal(err)
	}
	rec2.waitState(t, StateConnected, 60*time.Second)
	if n := rec2.urlCount(); n != 0 {
		t.Fatalf("restart asked for sign-in again (%d addresses); states: %s", n, rec2.sequence())
	}
}

func TestAuthKeyForwardReachAndPeers(t *testing.T) {
	url, _ := startControl(t, func(c *testcontrol.Server) { c.RequireAuthKey = "test-key" })

	a, recA, cfgA := newNode(t, url, "alpha", "test-key", newMemStore())
	b, recB, cfgB := newNode(t, url, "bravo", "test-key", newMemStore())
	if err := a.Start(cfgA); err != nil {
		t.Fatal(err)
	}
	if err := b.Start(cfgB); err != nil {
		t.Fatal(err)
	}
	recA.waitState(t, StateConnected, 60*time.Second)
	recB.waitState(t, StateConnected, 60*time.Second)

	for _, r := range []*recorder{recA, recB} {
		if n := r.urlCount(); n != 0 {
			t.Errorf("auth-key node was shown a sign-in address (%d)", n)
		}
		if strings.Contains(r.sequence(), StateNeedsLogin) {
			t.Errorf("auth-key node surfaced needs_login: %s", r.sequence())
		}
	}

	stB, err := b.Status()
	if err != nil || stB.IPv4 == "" {
		t.Fatalf("bravo status: %+v, %v", stB, err)
	}
	remote := net.JoinHostPort(stB.IPv4, "7777")

	// An echo service on bravo, reachable only across the tailnet.
	bs, err := b.current()
	if err != nil {
		t.Fatal(err)
	}
	ln, err := bs.srv.Listen("tcp", ":7777")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func() { defer c.Close(); _, _ = io.Copy(c, c) }()
		}
	}()

	// Peers show up in each other's map asynchronously.
	var ms int
	waitFor(t, 30*time.Second, "alpha to reach bravo", func() error {
		var err error
		ms, err = a.Reach(remote, 3000)
		return err
	})
	if ms < 0 {
		t.Fatalf("reach reported %d ms", ms)
	}

	port, err := a.Forward("echo", remote, 0)
	if err != nil {
		t.Fatal(err)
	}
	if port == 0 {
		t.Fatal("forward did not report the bound port")
	}
	c, err := net.DialTimeout("tcp", net.JoinHostPort("127.0.0.1", itoa(port)), 5*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	_ = c.SetDeadline(time.Now().Add(10 * time.Second))
	if _, err := c.Write([]byte("hello tailnet")); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, len("hello tailnet"))
	if _, err := io.ReadFull(c, buf); err != nil || string(buf) != "hello tailnet" {
		t.Fatalf("echo through forward: %q, %v", buf, err)
	}
	_ = c.Close()

	peers, err := a.PeersJSON()
	if err != nil || !strings.Contains(peers, `"bravo"`) {
		t.Fatalf("peers: %s, %v", peers, err)
	}

	// Closing the forward frees the port.
	a.Unforward("echo")
	if c, err := net.DialTimeout("tcp", net.JoinHostPort("127.0.0.1", itoa(port)), time.Second); err == nil {
		c.Close()
		t.Fatal("forward still accepting after Unforward")
	}
}

func TestBadAuthKeyIsReportedNotSilent(t *testing.T) {
	url, _ := startControl(t, func(c *testcontrol.Server) { c.RequireAuthKey = "right-key" })
	e, rec, cfg := newNode(t, url, "wrong", "wrong-key", newMemStore())
	if err := e.Start(cfg); err != nil {
		t.Fatal(err)
	}

	deadline := time.After(45 * time.Second)
	for {
		select {
		case s := <-rec.stateCh:
			if s == StateConnected {
				t.Fatalf("connected with the wrong key; states: %s", rec.sequence())
			}
			if s == StateError {
				t.Logf("observed: %s | details: %v", rec.sequence(), rec.details)
				return
			}
		case <-deadline:
			t.Fatalf("a wrong auth key was never reported as an error; states: %s", rec.sequence())
		}
	}
}

// TestStartVPNWiresTunThroughToTheRunningNode is an end-to-end check that StartVPN's
// fd plumbing actually reaches a running tsnet.Server: the node signs in and reaches
// StateConnected with a real (if fake-backed) tun.Device wired in, and Stop still
// closes it. It cannot exercise real packet routing — that needs an actual kernel tun
// interface, which only Android's VpnService.Builder.establish can create — see
// androidtun_test.go's fdPair for what stands in for it here.
func TestStartVPNWiresTunThroughToTheRunningNode(t *testing.T) {
	url, _ := startControl(t, func(c *testcontrol.Server) { c.RequireAuthKey = "k" })
	e, rec, cfg := newNode(t, url, "vpn-node", "k", newMemStore())

	fd, kernel := fdPair(t)
	defer kernel.Close()
	if err := e.StartVPN(cfg, fd, 1280); err != nil {
		t.Fatal(err)
	}
	rec.waitState(t, StateConnected, 60*time.Second)

	st, err := e.Status()
	if err != nil || st.IPv4 == "" {
		t.Fatalf("status with a VPN tun wired in: %+v, %v", st, err)
	}

	// Stop must complete without hanging or panicking: wgengine's own shutdown
	// already closes whatever tun.Device it was configured with, and this
	// package's stopLocked closes it again unconditionally on top of that — the
	// two closes racing, or landing in either order, must be harmless. (That the
	// fd is actually released is androidtun_test.go's job, in a context with no
	// other fd activity to confuse the check: a real tsnet node here opens and
	// closes plenty of fds of its own during shutdown, which makes asserting
	// anything about one specific fd number unreliable.)
	done := make(chan struct{})
	go func() { e.Stop(); close(done) }()
	select {
	case <-done:
	case <-time.After(10 * time.Second):
		t.Fatal("Stop did not return")
	}
}

// TestStartVPNRejectsABadTun confirms StartVPN validates the fd/mtu it is given
// before ever touching the engine's running state, the same discipline Start already
// applies to Config via validateConfig.
func TestStartVPNRejectsABadTun(t *testing.T) {
	e := NewEngine(newMemStore(), newRecorder())
	cfg := &Config{Dir: scratch(t), Hostname: "bad-tun"}
	if err := e.StartVPN(cfg, -1, 1280); err == nil {
		t.Fatal("negative fd must be rejected")
	}
	if e.run != nil {
		t.Fatal("a rejected StartVPN must not leave the engine marked running")
	}
}

func TestStopIsIdempotentAndDoubleStartRejected(t *testing.T) {
	url, _ := startControl(t, func(c *testcontrol.Server) { c.RequireAuthKey = "k" })
	e, rec, cfg := newNode(t, url, "solo", "k", newMemStore())
	e.Stop() // stopping a stopped engine is a no-op
	if err := e.Start(cfg); err != nil {
		t.Fatal(err)
	}
	if err := e.Start(cfg); err == nil {
		t.Fatal("second Start must be rejected while running")
	}
	rec.waitState(t, StateConnected, 60*time.Second)
	e.Stop()
	e.Stop()
	if _, err := e.Status(); err == nil {
		t.Fatal("Status on a stopped engine must fail")
	}
}

func TestLibraryLogStateStaysInTheScratchDirectory(t *testing.T) {
	url, _ := startControl(t, func(c *testcontrol.Server) { c.RequireAuthKey = "k" })
	e, rec, cfg := newNode(t, url, "logs", "k", newMemStore())
	if err := e.Start(cfg); err != nil {
		t.Fatal(err)
	}
	logs := os.Getenv("TS_LOGS_DIR")
	if !strings.HasPrefix(logs, cfg.Dir+string(filepath.Separator)) {
		t.Fatalf("log state directory %q is not inside the scratch directory %q", logs, cfg.Dir)
	}
	if fi, err := os.Stat(logs); err != nil || !fi.IsDir() {
		t.Fatalf("log state directory is not usable: %v", err)
	}
	rec.waitState(t, StateConnected, 60*time.Second)
	e.Stop()
	if _, err := os.Stat(logs); !os.IsNotExist(err) {
		t.Fatalf("log state survived Stop: %v", err)
	}
}

func TestAuthKeyIsNeverPersisted(t *testing.T) {
	const key = "unit-test-auth-key-0123456789"
	url, _ := startControl(t, func(c *testcontrol.Server) { c.RequireAuthKey = key })
	store := newMemStore()
	e, rec, cfg := newNode(t, url, "keeper", key, store)
	if err := e.Start(cfg); err != nil {
		t.Fatal(err)
	}
	rec.waitState(t, StateConnected, 60*time.Second)
	e.Stop()

	// Without this the loop below would pass on an empty store.
	if len(store.keys()) == 0 {
		t.Fatal("nothing was persisted, so this check proves nothing")
	}
	for _, k := range store.keys() {
		v, _ := store.Load(k)
		if strings.Contains(string(v), key) {
			t.Fatalf("auth key found in stored entry %q", k)
		}
	}
}

// --- helpers -----------------------------------------------------------------

func waitFor(t *testing.T, d time.Duration, what string, fn func() error) {
	t.Helper()
	deadline := time.Now().Add(d)
	var last error
	for time.Now().Before(deadline) {
		if last = fn(); last == nil {
			return
		}
		time.Sleep(300 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s: %v", what, last)
}

func itoa(n int) string {
	const digits = "0123456789"
	if n == 0 {
		return "0"
	}
	var b []byte
	for n > 0 {
		b = append([]byte{digits[n%10]}, b...)
		n /= 10
	}
	return string(b)
}
