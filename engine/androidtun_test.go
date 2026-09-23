package tsengine

import (
	"bytes"
	"os"
	"syscall"
	"testing"
	"time"
)

// fdPair returns two connected, datagram-mode file descriptors: one write on one side
// arrives as exactly one read on the other, the same message-boundary behavior a real
// tun character device has (androidTUN's Read/Write contract depends on it). It stands
// in for the fd VpnService.establish would otherwise hand over; nothing here claims to
// exercise a real kernel tun interface or Android's VpnService itself.
func fdPair(t *testing.T) (androidSide int, kernelSide *os.File) {
	t.Helper()
	fds, err := syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_DGRAM, 0)
	if err != nil {
		t.Fatalf("socketpair: %v", err)
	}
	t.Cleanup(func() { _ = syscall.Close(fds[1]) })
	return fds[0], os.NewFile(uintptr(fds[1]), "kernel-side")
}

func TestNewAndroidTUNRejectsBadInput(t *testing.T) {
	if _, err := newAndroidTUN(-1, 1280); err == nil {
		t.Error("negative fd must be rejected")
	}
	fd, kernel := fdPair(t)
	defer kernel.Close()
	if _, err := newAndroidTUN(fd, 0); err == nil {
		t.Error("zero mtu must be rejected")
	}
	if _, err := newAndroidTUN(fd, -1); err == nil {
		t.Error("negative mtu must be rejected")
	}
}

func TestAndroidTUNReadWriteRoundTrip(t *testing.T) {
	fd, kernel := fdPair(t)
	defer kernel.Close()
	dev, err := newAndroidTUN(fd, 1280)
	if err != nil {
		t.Fatal(err)
	}
	defer dev.Close()

	// Kernel side -> Read: one packet written arrives as exactly one read, at the
	// requested offset, with the requested size reported back.
	packet := []byte("a fake IP packet")
	if _, err := kernel.Write(packet); err != nil {
		t.Fatal(err)
	}
	bufs := [][]byte{make([]byte, 4+len(packet)+16)}
	sizes := []int{0}
	n, err := dev.Read(bufs, sizes, 4)
	if err != nil {
		t.Fatal(err)
	}
	if n != 1 {
		t.Fatalf("Read reported %d packets, want 1", n)
	}
	if sizes[0] != len(packet) {
		t.Fatalf("Read size = %d, want %d", sizes[0], len(packet))
	}
	if got := bufs[0][4 : 4+sizes[0]]; !bytes.Equal(got, packet) {
		t.Fatalf("Read payload = %q, want %q", got, packet)
	}

	// Write -> kernel side: each element of bufs arrives as its own datagram.
	out := [][]byte{
		append([]byte("XX"), []byte("first")...),
		append([]byte("XX"), []byte("second")...),
	}
	nw, err := dev.Write(out, 2)
	if err != nil {
		t.Fatal(err)
	}
	if nw != 2 {
		t.Fatalf("Write reported %d packets, want 2", nw)
	}
	readBack := make([]byte, 64)
	for _, want := range []string{"first", "second"} {
		_ = kernel.SetReadDeadline(time.Now().Add(5 * time.Second))
		rn, err := kernel.Read(readBack)
		if err != nil {
			t.Fatal(err)
		}
		if string(readBack[:rn]) != want {
			t.Fatalf("kernel side received %q, want %q", readBack[:rn], want)
		}
	}
}

// TestAndroidTUNCloseUnblocksAConcurrentRead is a regression test for a real hang
// found on-device (Light Phone III, arm64) and confirmed not to be test-harness noise
// with a standalone probe run directly on the phone: Close() only interrupts a Read()
// blocked in another goroutine when the fd was already non-blocking at the point it
// was handed to os.NewFile. Without that, closing a device while wgengine's own
// read-pump goroutine is mid-Read on it — the ordinary case, since that goroutine
// spends nearly all its time blocked exactly there — hangs Stop forever.
// newAndroidTUN sets the fd non-blocking itself for exactly this reason; this test
// pins that down so it cannot regress silently.
func TestAndroidTUNCloseUnblocksAConcurrentRead(t *testing.T) {
	fd, kernel := fdPair(t)
	defer kernel.Close()
	dev, err := newAndroidTUN(fd, 1280)
	if err != nil {
		t.Fatal(err)
	}

	readReturned := make(chan struct{})
	go func() {
		defer close(readReturned)
		bufs := [][]byte{make([]byte, 2048)}
		sizes := []int{0}
		_, _ = dev.Read(bufs, sizes, 0) // blocks until data arrives or dev is closed
	}()

	// Give the goroutine a real chance to reach the blocking read before closing.
	time.Sleep(100 * time.Millisecond)
	if err := dev.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}

	select {
	case <-readReturned:
	case <-time.After(3 * time.Second):
		t.Fatal("Close() did not unblock a concurrent Read() within 3s — this is the on-device hang, reproduced")
	}
}

func TestAndroidTUNMTUNameEventsAndClose(t *testing.T) {
	fd, kernel := fdPair(t)
	defer kernel.Close()
	dev, err := newAndroidTUN(fd, 1280)
	if err != nil {
		t.Fatal(err)
	}

	if mtu, err := dev.MTU(); err != nil || mtu != 1280 {
		t.Fatalf("MTU() = %d, %v, want 1280, nil", mtu, err)
	}
	if name, err := dev.Name(); err != nil || name == "" {
		t.Fatalf("Name() = %q, %v, want a non-empty name, nil", name, err)
	}
	if dev.BatchSize() != 1 {
		t.Fatalf("BatchSize() = %d, want 1", dev.BatchSize())
	}
	if dev.File() == nil {
		t.Fatal("File() returned nil")
	}

	// Android has already established the interface by the time this package sees
	// the fd: a single EventUp is what tsnet needs to treat it as already usable.
	select {
	case ev := <-dev.Events():
		if ev != 1 { // tun.EventUp
			t.Fatalf("Events() delivered %v, want EventUp", ev)
		}
	default:
		t.Fatal("Events() delivered nothing")
	}

	if err := dev.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}
	// Closing must close the fd: a further read on it must fail, not hang.
	buf := make([]byte, 1)
	if _, err := dev.File().Read(buf); err == nil {
		t.Fatal("File() usable for reading after Close")
	}
}
