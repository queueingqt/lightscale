// Package tsengine embeds a userspace Tailscale node for a LightOS tool.
//
// It needs no VPN service and no special permission beyond network access: the
// node runs entirely inside the host process and exposes the tailnet to that
// process only, through Dial, Reach and loopback Forwards.
//
// Persistence is confined to the host-supplied SecretStore, so node keys never
// reach disk unless the host chooses to write them there. Nothing else the
// engine touches needs to survive: its scratch directory is disposable. It is
// wiped on Start and on Stop, and the library's log buffers are deleted as soon
// as a login completes.
package tsengine

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"tailscale.com/client/local"
	"tailscale.com/envknob"
	"tailscale.com/ipn"
	"tailscale.com/tsnet"
	"tailscale.com/types/logger"
)

// States reported through Listener.OnState. The strings are a stable contract
// with the host UI.
const (
	StateStopped       = "stopped"
	StateStarting      = "starting"
	StateNeedsLogin    = "needs_login"
	StateNeedsApproval = "needs_approval"
	StateConnecting    = "connecting"
	StateConnected     = "connected"
	StateError         = "error"
)

// Listener receives engine events on engine-owned goroutines, never on the
// caller's thread. Implementations must be thread-safe, must not block, and
// must not call back into the Engine.
type Listener interface {
	// OnState reports a state change. detail is empty except for StateError,
	// where it is a message suitable for showing to the user.
	OnState(state string, detail string)
	// OnAuthURL reports the interactive sign-in address. It is a short-lived
	// credential: show it, never log or persist it.
	OnAuthURL(url string)
}

// SecretStore is the only place the engine persists anything. The host backs it
// with encrypted storage.
type SecretStore interface {
	// Load returns the value for key, or an empty result when there is none.
	Load(key string) ([]byte, error)
	// Save stores value under key. An empty value deletes the key.
	Save(key string, value []byte) error
}

// Config describes one engine run.
type Config struct {
	// Dir is a scratch directory owned by the engine. Its contents are
	// disposable and are wiped on Start and Stop. It must be an absolute path.
	Dir string
	// Hostname is the name this node registers under.
	Hostname string
	// ControlURL selects a self-hosted control server. Empty selects the
	// library default.
	ControlURL string
	// AuthKey registers the node without interactive sign-in. It is used once
	// and never persisted by this package.
	AuthKey string
	// Ephemeral removes the node from the network shortly after it goes offline.
	Ephemeral bool
}

// Engine is one userspace tailnet node. Create it with NewEngine.
type Engine struct {
	store SecretStore
	lis   Listener

	mu  sync.Mutex
	run *running // nil while stopped
}

type running struct {
	srv     *tsnet.Server
	lc      *local.Client
	dir     string
	haveKey bool
	cancel  context.CancelFunc
	watch   sync.WaitGroup
	fwd     map[string]*forward
}

// NewEngine returns a stopped engine. store and lis are required.
func NewEngine(store SecretStore, lis Listener) *Engine {
	return &Engine{store: store, lis: lis}
}

var hostnamePattern = regexp.MustCompile(`^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$`)

func validateConfig(cfg *Config) error {
	if cfg == nil {
		return errors.New("config is required")
	}
	if err := validateScratchDir(cfg.Dir); err != nil {
		return err
	}
	if !hostnamePattern.MatchString(cfg.Hostname) {
		return errors.New("hostname must be 1-63 characters: lowercase letters, digits and hyphens")
	}
	if cfg.ControlURL != "" {
		u, err := url.Parse(cfg.ControlURL)
		if err != nil || (u.Scheme != "https" && u.Scheme != "http") || u.Host == "" {
			return errors.New("control server address must be a full http or https address")
		}
	}
	return nil
}

// Start brings the node up. It returns once the node has been created; sign-in
// and connection progress arrive through the Listener.
func (e *Engine) Start(cfg *Config) error {
	if err := validateConfig(cfg); err != nil {
		return err
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.run != nil {
		return errors.New("engine is already started")
	}
	if err := resetScratchDir(cfg.Dir); err != nil {
		return fmt.Errorf("preparing scratch directory: %w", err)
	}

	// The library keeps some log state of its own, socket statistics for one, and
	// looks for a directory to put it in. An Android app has no home, cache or
	// working directory it can name, and the library panics, taking the whole
	// process with it, when it finds nowhere. Point it at the scratch directory,
	// where it is wiped along with everything else.
	logsDir := filepath.Join(filepath.Clean(cfg.Dir), "logs")
	if err := os.MkdirAll(logsDir, 0o700); err != nil {
		return fmt.Errorf("preparing scratch directory: %w", err)
	}
	if err := os.Setenv("TS_LOGS_DIR", logsDir); err != nil {
		return fmt.Errorf("preparing scratch directory: %w", err)
	}

	// Log upload is off, always: the host owns diagnostics, and a node on a
	// private network has no business sending its logs anywhere. The library also
	// writes a few lines through the standard logger, for instance when the default
	// route changes, and on Android that output reaches the system log.
	envknob.SetNoLogsNoSupport()
	log.SetOutput(io.Discard)

	key := strings.TrimSpace(cfg.AuthKey)
	srv := &tsnet.Server{
		Dir:        cfg.Dir,
		Store:      storeAdapter{e.store},
		Hostname:   cfg.Hostname,
		AuthKey:    key,
		ControlURL: cfg.ControlURL,
		Ephemeral:  cfg.Ephemeral,
		// Both default to a writer that reaches the system log, which would
		// carry the sign-in address. Discard them explicitly.
		Logf:     logger.Discard,
		UserLogf: logger.Discard,
	}

	e.emit(StateStarting, "")
	if err := srv.Start(); err != nil {
		_ = srv.Close()
		_ = wipeScratchDir(cfg.Dir)
		e.emit(StateError, err.Error())
		return err
	}
	lc, err := srv.LocalClient()
	if err != nil {
		_ = srv.Close()
		_ = wipeScratchDir(cfg.Dir)
		e.emit(StateError, err.Error())
		return err
	}

	ctx, cancel := context.WithCancel(context.Background())
	r := &running{
		srv:     srv,
		lc:      lc,
		dir:     cfg.Dir,
		haveKey: key != "",
		cancel:  cancel,
		fwd:     map[string]*forward{},
	}
	e.run = r
	r.watch.Add(1)
	go e.watchBus(ctx, r)
	return nil
}

// Stop tears the node down, closes every forward and wipes the scratch
// directory. It is safe to call when already stopped.
func (e *Engine) Stop() {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.stopLocked()
}

func (e *Engine) stopLocked() {
	r := e.run
	if r == nil {
		return
	}
	e.run = nil
	r.cancel()
	for id, f := range r.fwd {
		f.close()
		delete(r.fwd, id)
	}
	r.watch.Wait()
	_ = r.srv.Close()
	_ = wipeScratchDir(r.dir)
	e.emit(StateStopped, "")
}

// Logout removes this node from the network and stops the engine. The host
// must then discard everything it holds in the SecretStore.
func (e *Engine) Logout() error {
	e.mu.Lock()
	defer e.mu.Unlock()
	r := e.run
	if r == nil {
		return errors.New("engine is not started")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	err := r.lc.Logout(ctx)
	e.stopLocked()
	return err
}

func (e *Engine) emit(state, detail string) {
	if e.lis != nil {
		e.lis.OnState(state, detail)
	}
}

func (e *Engine) offerURL(last, next string) string {
	if next == "" || next == last {
		return last
	}
	if e.lis != nil {
		e.lis.OnAuthURL(next)
	}
	return next
}

func mapState(s ipn.State, haveKey bool) string {
	switch s {
	case ipn.Running:
		return StateConnected
	case ipn.Starting:
		return StateConnecting
	case ipn.NeedsMachineAuth:
		return StateNeedsApproval
	case ipn.NeedsLogin:
		// With an auth key the backend passes through this state on its way
		// to Running; surfacing it would flash a sign-in prompt at the user.
		if haveKey {
			return StateStarting
		}
		return StateNeedsLogin
	case ipn.Stopped:
		return StateStopped
	default:
		return StateStarting
	}
}

// watchBus turns the node's notification stream into Listener events.
func (e *Engine) watchBus(ctx context.Context, r *running) {
	defer r.watch.Done()
	w, err := r.lc.WatchIPNBus(ctx, ipn.NotifyInitialState|ipn.NotifyNoPrivateKeys)
	if err != nil {
		if ctx.Err() == nil {
			e.emit(StateError, err.Error())
		}
		return
	}
	defer w.Close()

	lastURL := ""
	for {
		n, err := w.Next()
		if err != nil {
			if ctx.Err() == nil {
				e.emit(StateError, err.Error())
			}
			return
		}
		if n.ErrMessage != nil {
			e.emit(StateError, *n.ErrMessage)
		}
		if n.BrowseToURL != nil && !r.haveKey {
			lastURL = e.offerURL(lastURL, *n.BrowseToURL)
		}
		if n.State == nil {
			continue
		}
		e.emit(mapState(*n.State, r.haveKey), "")
		switch *n.State {
		case ipn.NeedsLogin:
			if !r.haveKey {
				lastURL = e.offerURL(lastURL, e.pendingAuthURL(ctx, r))
			}
		case ipn.Running:
			scrubLogBuffers(r.dir)
		}
	}
}

// pendingAuthURL returns the sign-in address already in flight, or asks for
// one. The node can create its address before the watcher attaches, so this is
// what guarantees the host sees it. When it has to ask, the address arrives
// later on the bus.
func (e *Engine) pendingAuthURL(ctx context.Context, r *running) string {
	st, err := r.lc.StatusWithoutPeers(ctx)
	if err == nil && st.AuthURL != "" {
		return st.AuthURL
	}
	_ = r.lc.StartLoginInteractive(ctx)
	return ""
}
