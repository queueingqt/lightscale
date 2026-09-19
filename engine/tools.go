//go:build tools

// Keeps the mobile binding tool's runtime support in go.mod so the Android
// library can be generated.
package tsengine

import _ "golang.org/x/mobile/bind"
