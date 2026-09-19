//go:build !android

package tsengine

// setDefaultRouteInterface does nothing off Android, where the node library reads
// the default route from the system itself.
func setDefaultRouteInterface(string) {}
