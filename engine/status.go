package tsengine

import (
	"context"
	"encoding/json"
	"errors"
	"sort"
	"time"

	"tailscale.com/ipn"
)

const statusTimeout = 5 * time.Second

// Status is a snapshot of the node.
type Status struct {
	// State is one of the State constants.
	State string
	// IPv4 and IPv6 are this node's tailnet addresses; empty until connected.
	IPv4 string
	IPv6 string
	// Name is this node's name on the network.
	Name string
	// Tailnet is the name of the network the node has joined.
	Tailnet string
	// Peers counts the other devices this node can see; PeersOnline how many
	// of them are currently reachable.
	Peers       int
	PeersOnline int
}

type peerInfo struct {
	Name   string `json:"name"`
	IP     string `json:"ip"`
	Online bool   `json:"online"`
	OS     string `json:"os"`
}

// stateOf parses the backend state name the node library reports in a status
// snapshot. Unknown names fall through to NoState, which maps to "starting".
func stateOf(name string) ipn.State {
	for _, s := range []ipn.State{
		ipn.InUseOtherUser, ipn.NeedsLogin, ipn.NeedsMachineAuth,
		ipn.Stopped, ipn.Starting, ipn.Running,
	} {
		if s.String() == name {
			return s
		}
	}
	return ipn.NoState
}

func (e *Engine) current() (*running, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if e.run == nil {
		return nil, errors.New("engine is not started")
	}
	return e.run, nil
}

// Status returns a snapshot of the node.
func (e *Engine) Status() (*Status, error) {
	r, err := e.current()
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithTimeout(context.Background(), statusTimeout)
	defer cancel()
	st, err := r.lc.Status(ctx)
	if err != nil {
		return nil, err
	}
	out := &Status{State: mapState(stateOf(st.BackendState), r.haveKey)}
	for _, ip := range st.TailscaleIPs {
		if ip.Is4() && out.IPv4 == "" {
			out.IPv4 = ip.String()
		} else if ip.Is6() && out.IPv6 == "" {
			out.IPv6 = ip.String()
		}
	}
	if st.Self != nil {
		out.Name = st.Self.DNSName
	}
	if st.CurrentTailnet != nil {
		out.Tailnet = st.CurrentTailnet.Name
	}
	for _, p := range st.Peer {
		out.Peers++
		if p.Online {
			out.PeersOnline++
		}
	}
	return out, nil
}

// PeersJSON returns the other devices on the network as a JSON array of
// {name, ip, online, os}, sorted by name. Devices without an address are
// omitted.
func (e *Engine) PeersJSON() (string, error) {
	r, err := e.current()
	if err != nil {
		return "", err
	}
	ctx, cancel := context.WithTimeout(context.Background(), statusTimeout)
	defer cancel()
	st, err := r.lc.Status(ctx)
	if err != nil {
		return "", err
	}
	peers := make([]peerInfo, 0, len(st.Peer))
	for _, p := range st.Peer {
		if len(p.TailscaleIPs) == 0 {
			continue
		}
		name := p.HostName
		if name == "" {
			name = p.DNSName
		}
		peers = append(peers, peerInfo{
			Name:   name,
			IP:     p.TailscaleIPs[0].String(),
			Online: p.Online,
			OS:     p.OS,
		})
	}
	sort.Slice(peers, func(i, j int) bool { return peers[i].Name < peers[j].Name })
	b, err := json.Marshal(peers)
	if err != nil {
		return "", err
	}
	return string(b), nil
}

// Reach opens a connection to remote (host:port) across the tailnet and closes
// it again, returning how long the connection took in milliseconds. It is the
// engine's answer to "can I actually get to my server from here".
func (e *Engine) Reach(remote string, timeoutMillis int) (int, error) {
	r, err := e.current()
	if err != nil {
		return -1, err
	}
	if timeoutMillis <= 0 {
		timeoutMillis = int(dialTimeout / time.Millisecond)
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutMillis)*time.Millisecond)
	defer cancel()
	start := time.Now()
	c, err := r.srv.Dial(ctx, "tcp", remote)
	if err != nil {
		return -1, err
	}
	_ = c.Close()
	return int(time.Since(start) / time.Millisecond), nil
}
