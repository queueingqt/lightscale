package tsengine

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
)

// The scratch directory holds nothing that has to survive a restart: node
// state goes to the SecretStore. What the node library does write there is a
// log buffer and a log identity file, which can briefly hold a sign-in address
// and peer names, so the directory is wiped whenever it is not in use.

func validateScratchDir(dir string) error {
	if dir == "" {
		return errors.New("scratch directory is required")
	}
	clean := filepath.Clean(dir)
	// The directory is deleted recursively, so refuse anything that is not an
	// unmistakably specific absolute path.
	if !filepath.IsAbs(clean) || strings.Count(clean, string(filepath.Separator)) < 3 {
		return errors.New("scratch directory must be a specific absolute path")
	}
	return nil
}

func wipeScratchDir(dir string) error {
	if err := validateScratchDir(dir); err != nil {
		return err
	}
	return os.RemoveAll(filepath.Clean(dir))
}

func resetScratchDir(dir string) error {
	if err := wipeScratchDir(dir); err != nil {
		return err
	}
	return os.MkdirAll(filepath.Clean(dir), 0o700)
}

// scrubLogBuffers removes the node library's on-disk log buffers. Errors are
// ignored: this is best effort on top of the wipe at Stop.
func scrubLogBuffers(dir string) {
	matches, err := filepath.Glob(filepath.Join(filepath.Clean(dir), "tailscaled.log*.txt"))
	if err != nil {
		return
	}
	for _, m := range matches {
		_ = os.Remove(m)
	}
}
