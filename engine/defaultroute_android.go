package tsengine

import "tailscale.com/net/netmon"

// setDefaultRouteInterface tells the node library which interface carries the
// default route. On Android it cannot read the routing table itself, so this is
// the only way it learns.
func setDefaultRouteInterface(name string) {
	netmon.UpdateLastKnownDefaultRouteInterface(name)
}
