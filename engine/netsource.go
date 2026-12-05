package tsengine

import (
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"strings"

	"tailscale.com/net/netmon"
)

// NetworkSource lets the host describe the device's network interfaces.
//
// Android no longer lets an app list its interfaces through the routing socket the
// Go standard library uses, so the node library cannot find out for itself which
// networks the device is on and refuses to start. The library has a hook for the
// host to answer instead, and this is how the host uses it. Call
// Engine.SetNetworkSource before Start.
type NetworkSource interface {
	// Interfaces returns a JSON object:
	//
	//	{"default": "wlan0", "interfaces": [
	//	  {"name": "wlan0", "index": 3, "mtu": 1500, "up": true, "loopback": false,
	//	   "pointToPoint": false, "multicast": true, "addrs": ["192.0.2.5/24"]}],
	//	 "dns": ["192.0.2.1"]}
	//
	// "default" names the interface carrying the default route, or is empty when
	// there is none. "dns" lists the resolvers of the device's own network, never the
	// VPN's: the engine asks them for names the tailnet cannot answer. Each address is an IP and prefix length, with no zone suffix.
	Interfaces() (string, error)
}

type interfaceInfo struct {
	Name         string   `json:"name"`
	Index        int      `json:"index"`
	MTU          int      `json:"mtu"`
	Up           bool     `json:"up"`
	Loopback     bool     `json:"loopback"`
	PointToPoint bool     `json:"pointToPoint"`
	Multicast    bool     `json:"multicast"`
	Addrs        []string `json:"addrs"`
}

type networkSnapshot struct {
	Default    string          `json:"default"`
	Interfaces []interfaceInfo `json:"interfaces"`
	DNS        []string        `json:"dns"`
}

// SetNetworkSource makes src the node library's only source of interface
// information. Passing nil restores the library's own lookup.
func (e *Engine) SetNetworkSource(src NetworkSource) {
	if src == nil {
		netmon.RegisterInterfaceGetter(nil)
		return
	}
	netmon.RegisterInterfaceGetter(func() ([]netmon.Interface, error) {
		raw, err := src.Interfaces()
		if err != nil {
			return nil, err
		}
		snap, err := parseNetworkSnapshot(raw)
		if err != nil {
			return nil, err
		}
		// Refreshed on every lookup, which the network monitor repeats while the
		// device's networks change, so the default route follows them.
		setDefaultRouteInterface(snap.Default)
		setSystemDNS(snap.resolvers())
		return snap.interfaces()
	})
}

func parseNetworkSnapshot(raw string) (*networkSnapshot, error) {
	var snap networkSnapshot
	if err := json.Unmarshal([]byte(raw), &snap); err != nil {
		return nil, fmt.Errorf("network interface list is not valid: %w", err)
	}
	return &snap, nil
}

// resolvers returns the device's own DNS servers, skipping any that do not parse.
func (s *networkSnapshot) resolvers() []netip.Addr {
	var out []netip.Addr
	for _, d := range s.DNS {
		if a, err := netip.ParseAddr(stripZone(d)); err == nil {
			out = append(out, a.Unmap())
		}
	}
	return out
}

func (s *networkSnapshot) interfaces() ([]netmon.Interface, error) {
	out := make([]netmon.Interface, 0, len(s.Interfaces))
	for _, in := range s.Interfaces {
		if in.Name == "" {
			return nil, errors.New("network interface without a name")
		}
		var flags net.Flags
		if in.Up {
			flags |= net.FlagUp
		}
		if in.Loopback {
			flags |= net.FlagLoopback
		}
		if in.PointToPoint {
			flags |= net.FlagPointToPoint
		}
		if in.Multicast {
			flags |= net.FlagMulticast
		}
		if !in.Loopback && !in.PointToPoint {
			flags |= net.FlagBroadcast
		}
		addrs := make([]net.Addr, 0, len(in.Addrs))
		for _, a := range in.Addrs {
			prefix, err := netip.ParsePrefix(stripZone(a))
			if err != nil {
				return nil, fmt.Errorf("interface %s has an invalid address: %w", in.Name, err)
			}
			addrs = append(addrs, &net.IPNet{
				IP:   net.IP(prefix.Addr().AsSlice()),
				Mask: net.CIDRMask(prefix.Bits(), prefix.Addr().BitLen()),
			})
		}
		out = append(out, netmon.Interface{
			Interface: &net.Interface{Index: in.Index, MTU: in.MTU, Name: in.Name, Flags: flags},
			AltAddrs:  addrs,
		})
	}
	return out, nil
}

// stripZone removes an IPv6 zone suffix ("fe80::1%wlan0/64" becomes
// "fe80::1/64"), which the standard address parser does not accept in a prefix.
func stripZone(addr string) string {
	i := strings.IndexByte(addr, '%')
	if i < 0 {
		return addr
	}
	if j := strings.IndexByte(addr[i:], '/'); j >= 0 {
		return addr[:i] + addr[i+j:]
	}
	return addr[:i]
}
