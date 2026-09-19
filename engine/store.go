package tsengine

import "tailscale.com/ipn"

// storeAdapter presents the host's SecretStore as the node's state store.
//
// The node keeps its private keys in this store, so it is the one place where
// the host's encryption decides whether they are ever readable at rest.
type storeAdapter struct {
	s SecretStore
}

func (a storeAdapter) ReadState(id ipn.StateKey) ([]byte, error) {
	b, err := a.s.Load(string(id))
	if err != nil {
		return nil, err
	}
	if len(b) == 0 {
		return nil, ipn.ErrStateNotExist
	}
	return b, nil
}

func (a storeAdapter) WriteState(id ipn.StateKey, bs []byte) error {
	// A nil or empty value means delete, which is exactly the SecretStore
	// contract for an empty Save.
	return a.s.Save(string(id), bs)
}
