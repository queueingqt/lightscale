package tsengine

import (
	"errors"
	"fmt"
	"os"
	"sync"
	"sync/atomic"
	"syscall"

	"github.com/tailscale/wireguard-go/tun"
)

// androidTUN adapts a file descriptor Android's VpnService has already established
// (via VpnService.Builder.establish) into a tun.Device. Android — not this package —
// creates the interface, assigns its addresses and installs its routes; this type only
// reads and writes the raw IP packets already flowing across the fd it is given.
//
// It implements tun.Device directly rather than reusing tstun.New/wireguard-go's
// NativeTun: those create a tun interface themselves via /dev/net/tun and TUNSETIFF,
// which Android's sandbox does not allow a regular app to do. VpnService.establish is
// the only way to get a tun fd on Android, and it hands over an fd, not a device name.
type androidTUN struct {
	file      *os.File
	mtu       int
	events    chan tun.Event
	closeOnce sync.Once
	closeErr  error

	// dns answers lookups sent to the node's resolver. Nil until the node is up, in
	// which case those lookups are answered from the device's own resolvers alone.
	dns atomic.Pointer[dnsQuerier]
}

// setDNSQuerier gives the device the node's own resolver to ask first. See dnsproxy.go.
func (t *androidTUN) setDNSQuerier(q dnsQuerier) { t.dns.Store(&q) }

// newAndroidTUN takes ownership of fd: closing the returned Device closes fd. fd must
// be a tun character device already established and up (as VpnService.establish
// returns it), open for reading and writing raw IP packets with no additional framing.
func newAndroidTUN(fd int, mtu int) (tun.Device, error) {
	if fd < 0 {
		return nil, errors.New("tun file descriptor must not be negative")
	}
	if mtu <= 0 {
		return nil, errors.New("tun mtu must be positive")
	}
	// Confirmed on a real device (Light Phone III, arm64): without this, closing fd
	// from a different goroutine than the one blocked in Read on it does not unblock
	// that Read — Go only wires a concurrent Close into the runtime poller's
	// interrupt path, instead of a flat blocking syscall, when the fd was already
	// non-blocking at the time it was handed to os.NewFile. Without it, Stop can hang
	// forever waiting for wgengine's own read-pump goroutine to notice the device is
	// gone. ParcelFileDescriptor from VpnService.establish is not guaranteed to
	// already be non-blocking, so this package sets it explicitly rather than assume.
	if err := syscall.SetNonblock(fd, true); err != nil {
		return nil, fmt.Errorf("setting tun fd non-blocking: %w", err)
	}
	events := make(chan tun.Event, 1)
	// Android has already brought the interface up by the time it hands over the fd,
	// and gives this package no signal for the interface changing state later — tsnet
	// only reads this channel to learn interface state at all, so one EventUp
	// covering the device's whole lifetime, and nothing else, is the accurate story.
	events <- tun.EventUp
	return &androidTUN{
		file:   os.NewFile(uintptr(fd), "tun"),
		mtu:    mtu,
		events: events,
	}, nil
}

func (t *androidTUN) File() *os.File { return t.file }

// Read reads one packet per call: a tun character device on Android, like on Linux,
// returns exactly one packet per read(2), never a partial one and never more than one.
func (t *androidTUN) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	if len(bufs) == 0 {
		return 0, nil
	}
	for {
		n, err := t.file.Read(bufs[0][offset:])
		if err != nil {
			return 0, err
		}
		if req, ok := parseDNSQuery(bufs[0][offset : offset+n]); ok {
			go t.answerDNS(req)
			continue
		}
		sizes[0] = n
		return 1, nil
	}
}

// answerDNS replies to a lookup an app sent to the node's resolver. The reply is
// written straight to the device: it never goes through the node.
func (t *androidTUN) answerDNS(req dnsRequest) {
	var node dnsQuerier
	if q := t.dns.Load(); q != nil {
		node = *q
	}
	if reply := answerDNS(req, node, t.mtu); reply != nil {
		_, _ = t.file.Write(reply)
	}
}

// Write sends each of bufs as its own packet, matching Read's one-packet-per-call
// contract and a tun device's own framing (each write(2) is one packet).
func (t *androidTUN) Write(bufs [][]byte, offset int) (int, error) {
	for i, b := range bufs {
		if _, err := t.file.Write(b[offset:]); err != nil {
			return i, err
		}
	}
	return len(bufs), nil
}

func (t *androidTUN) MTU() (int, error) { return t.mtu, nil }

// Name is a fixed, cosmetic label: Android does not expose the kernel interface name
// this fd is attached to, and nothing in this package's Config depends on it.
func (t *androidTUN) Name() (string, error) { return "tun0", nil }

func (t *androidTUN) Events() <-chan tun.Event { return t.events }

// Close closes fd. It does not tear down the underlying interface: that is Android's
// VpnService's own responsibility, torn down when the service itself stops or the
// ParcelFileDescriptor it owns is closed on the Kotlin side.
//
// Idempotent, and safe to call concurrently: wgengine's own shutdown already closes
// whatever tun.Device it was configured with (userspaceEngine.Close by way of
// tstun.Wrapper.Close), so this package's own cleanup and wgengine's can both reach
// here without coordinating who goes first.
func (t *androidTUN) Close() error {
	t.closeOnce.Do(func() {
		close(t.events)
		t.closeErr = t.file.Close()
	})
	return t.closeErr
}

// BatchSize is 1: this package reads and writes one packet per fd operation, not
// wireguard-go's io_uring/recvmmsg batch path, which a plain character device fd (what
// VpnService.establish returns) does not support.
func (t *androidTUN) BatchSize() int { return 1 }
