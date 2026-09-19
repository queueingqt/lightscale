package tsengine

import (
	"context"
	"errors"
	"io"
	"net"
	"strconv"
	"sync"
	"time"
)

const (
	maxForwards = 16
	dialTimeout = 10 * time.Second
)

// forward accepts loopback connections and relays each one to a tailnet address.
type forward struct {
	remote string
	ln     net.Listener
	cancel context.CancelFunc
	wg     sync.WaitGroup
}

func (f *forward) close() {
	f.cancel()
	_ = f.ln.Close()
	f.wg.Wait()
}

// Forward listens on 127.0.0.1:localPort and relays every connection to remote,
// a host:port reachable on the tailnet. A localPort of 0 lets the system pick;
// the port actually bound is returned.
//
// The listener is bound to loopback only, and only to the one destination
// given here. Loopback is shared by every app on the device, so any of them can
// use the forward while it exists.
func (e *Engine) Forward(id, remote string, localPort int) (int, error) {
	if id == "" {
		return 0, errors.New("forward id is required")
	}
	host, port, err := net.SplitHostPort(remote)
	if err != nil || host == "" {
		return 0, errors.New("destination must be host:port")
	}
	if p, err := strconv.Atoi(port); err != nil || p < 1 || p > 65535 {
		return 0, errors.New("destination port must be 1-65535")
	}
	if localPort < 0 || localPort > 65535 {
		return 0, errors.New("local port must be 0-65535")
	}

	e.mu.Lock()
	defer e.mu.Unlock()
	r := e.run
	if r == nil {
		return 0, errors.New("engine is not started")
	}
	if _, dup := r.fwd[id]; dup {
		return 0, errors.New("a forward with this id already exists")
	}
	if len(r.fwd) >= maxForwards {
		return 0, errors.New("too many forwards")
	}

	ln, err := net.Listen("tcp", net.JoinHostPort("127.0.0.1", strconv.Itoa(localPort)))
	if err != nil {
		return 0, err
	}
	ctx, cancel := context.WithCancel(context.Background())
	f := &forward{remote: remote, ln: ln, cancel: cancel}
	r.fwd[id] = f

	f.wg.Add(1)
	go func() {
		defer f.wg.Done()
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			f.wg.Add(1)
			go func() {
				defer f.wg.Done()
				relay(ctx, r, c, remote)
			}()
		}
	}()
	return ln.Addr().(*net.TCPAddr).Port, nil
}

// Unforward closes the forward with the given id. Unknown ids are ignored.
func (e *Engine) Unforward(id string) {
	e.mu.Lock()
	r := e.run
	var f *forward
	if r != nil {
		f = r.fwd[id]
		delete(r.fwd, id)
	}
	e.mu.Unlock()
	if f != nil {
		f.close()
	}
}

func relay(ctx context.Context, r *running, local net.Conn, remote string) {
	defer local.Close()
	dctx, cancel := context.WithTimeout(ctx, dialTimeout)
	defer cancel()
	up, err := r.srv.Dial(dctx, "tcp", remote)
	if err != nil {
		return
	}
	defer up.Close()

	// Closing both ends is what unblocks the copies when the forward is torn
	// down while a connection is mid-transfer.
	stop := context.AfterFunc(ctx, func() {
		_ = local.Close()
		_ = up.Close()
	})
	defer stop()

	done := make(chan struct{}, 2)
	pipe := func(dst, src net.Conn) {
		_, _ = io.Copy(dst, src)
		if cw, ok := dst.(interface{ CloseWrite() error }); ok {
			_ = cw.CloseWrite()
		}
		done <- struct{}{}
	}
	go pipe(up, local)
	go pipe(local, up)
	<-done
	<-done
}
