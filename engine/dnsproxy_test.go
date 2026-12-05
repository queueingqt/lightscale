package tsengine

import (
	"context"
	"encoding/binary"
	"errors"
	"net/netip"
	"testing"
	"time"
)

// dnsQueryBytes is a wire-format A query for name with the given id.
func dnsQueryBytes(id uint16, name string) []byte {
	q := make([]byte, dnsHeaderLen)
	binary.BigEndian.PutUint16(q[0:2], id)
	q[2] = 0x01 // RD
	q[5] = 1    // QDCOUNT
	start := 0
	for i := 0; i <= len(name); i++ {
		if i == len(name) || name[i] == '.' {
			q = append(q, byte(i-start))
			q = append(q, name[start:i]...)
			start = i + 1
		}
	}
	return append(q, 0, 0, 1, 0, 1)
}

// dnsAnswerBytes turns a query into a response ending in one marker byte.
func dnsAnswerBytes(q []byte, rcode byte) []byte {
	out := append([]byte(nil), q...)
	out[2] |= 0x80
	out[3] = rcode
	return append(out, 0xAA)
}

func udpPacket(src, dst string, sport, dport uint16, payload []byte) []byte {
	total := ipv4HeaderLen + udpHeaderLen + len(payload)
	p := make([]byte, total)
	p[0] = 0x45
	binary.BigEndian.PutUint16(p[2:4], uint16(total))
	p[8], p[9] = 64, 17
	s, d := netip.MustParseAddr(src).As4(), netip.MustParseAddr(dst).As4()
	copy(p[12:16], s[:])
	copy(p[16:20], d[:])
	binary.BigEndian.PutUint16(p[20:22], sport)
	binary.BigEndian.PutUint16(p[22:24], dport)
	binary.BigEndian.PutUint16(p[24:26], uint16(udpHeaderLen+len(payload)))
	copy(p[28:], payload)
	return p
}

func TestParseDNSQuerySelectsOnlyLookupsToTheNodeResolver(t *testing.T) {
	q := dnsQueryBytes(7, "example.com")
	if req, ok := parseDNSQuery(udpPacket("100.64.0.2", "100.100.100.100", 40000, 53, q)); !ok || req.srcPort != 40000 {
		t.Fatalf("a lookup to the node resolver must be taken: ok=%v req=%+v", ok, req)
	}
	for name, pkt := range map[string][]byte{
		"other destination": udpPacket("100.64.0.2", "100.64.0.9", 40000, 53, q),
		"other port":        udpPacket("100.64.0.2", "100.100.100.100", 40000, 5353, q),
		"too short":         {0x45, 0, 0},
		"a DNS response":    udpPacket("100.64.0.2", "100.100.100.100", 40000, 53, dnsAnswerBytes(q, 0)),
	} {
		if _, ok := parseDNSQuery(pkt); ok {
			t.Errorf("%s must be left alone", name)
		}
	}
}

func TestBuildDNSReplyIsAValidPacketBackToTheApp(t *testing.T) {
	req := dnsRequest{srcAddr: [4]byte{100, 64, 0, 2}, srcPort: 40000}
	p := buildDNSReply(req, []byte("payload-bytes"))
	if got := ipChecksum(p[:ipv4HeaderLen]); got != 0 {
		t.Errorf("IPv4 header checksum does not verify: %#x", got)
	}
	if netip.AddrFrom4([4]byte(p[12:16])) != magicDNSAddr || p[16] != 100 || p[19] != 2 {
		t.Errorf("wrong addresses: % x", p[12:20])
	}
	if binary.BigEndian.Uint16(p[20:22]) != 53 || binary.BigEndian.Uint16(p[22:24]) != 40000 {
		t.Errorf("wrong ports: % x", p[20:24])
	}
	if string(p[28:]) != "payload-bytes" {
		t.Errorf("payload = %q", p[28:])
	}
}

func TestAnswerDNSPrefersTheNodeResolver(t *testing.T) {
	node := func(_ context.Context, query []byte, _ netip.AddrPort) ([]byte, error) {
		return dnsAnswerBytes(query, 0), nil
	}
	req := dnsRequest{payload: dnsQueryBytes(9, "host.tailnet.ts.net"), srcAddr: [4]byte{100, 64, 0, 2}, srcPort: 1}
	reply := answerDNS(req, node, 1280)
	if reply == nil || reply[len(reply)-1] != 0xAA {
		t.Fatalf("expected the node's answer, got % x", reply)
	}
}

func TestAnswerDNSGivesServfailWhenNothingCanAnswer(t *testing.T) {
	setSystemDNS(nil)
	node := func(context.Context, []byte, netip.AddrPort) ([]byte, error) {
		return nil, errors.New("no upstream resolvers set")
	}
	req := dnsRequest{payload: dnsQueryBytes(11, "example.com"), srcAddr: [4]byte{100, 64, 0, 2}, srcPort: 1}
	reply := answerDNS(req, node, 1280)
	if reply == nil {
		t.Fatal("an app must get an answer, not silence")
	}
	dns := reply[ipv4HeaderLen+udpHeaderLen:]
	if dns[3]&0x0f != 2 || binary.BigEndian.Uint16(dns[0:2]) != 11 {
		t.Errorf("want SERVFAIL for id 11, got % x", dns[:4])
	}
}

func TestAnswerDNSTruncatesAnAnswerTooBigForTheTun(t *testing.T) {
	node := func(_ context.Context, query []byte, _ netip.AddrPort) ([]byte, error) {
		return append(dnsAnswerBytes(query, 0), make([]byte, 2000)...), nil
	}
	req := dnsRequest{payload: dnsQueryBytes(5, "big.example.com"), srcAddr: [4]byte{100, 64, 0, 2}, srcPort: 1}
	reply := answerDNS(req, node, 1280)
	if reply == nil || len(reply) > 1280 || reply[ipv4HeaderLen+udpHeaderLen+2]&0x02 == 0 {
		t.Fatalf("want a TC reply within the MTU, got %d bytes", len(reply))
	}
}

func TestUpstreamSkipsResolversInsideTheTailnetRange(t *testing.T) {
	// Asking a resolver in 100.64.0.0/10 would only loop back into the tun.
	setSystemDNS([]netip.Addr{netip.MustParseAddr("100.100.100.100")})
	defer setSystemDNS(nil)
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	if out := resolveUpstream(ctx, dnsQueryBytes(1, "example.com")); out != nil {
		t.Errorf("got an answer from a resolver inside the tailnet range: % x", out)
	}
}

func TestAndroidTUNReadAnswersDNSItselfAndPassesOtherPackets(t *testing.T) {
	fd, kernel := fdPair(t)
	defer kernel.Close()
	dev, err := newAndroidTUN(fd, 1280)
	if err != nil {
		t.Fatal(err)
	}
	defer dev.Close()
	dev.(*androidTUN).setDNSQuerier(func(_ context.Context, q []byte, _ netip.AddrPort) ([]byte, error) {
		return dnsAnswerBytes(q, 0), nil
	})

	dnsPkt := udpPacket("100.64.0.2", "100.100.100.100", 40000, 53, dnsQueryBytes(3, "x.example.com"))
	peerPkt := udpPacket("100.64.0.2", "100.64.0.9", 40000, 8080, []byte("hi"))
	for _, p := range [][]byte{dnsPkt, peerPkt} {
		if _, err := kernel.Write(p); err != nil {
			t.Fatal(err)
		}
	}

	bufs := [][]byte{make([]byte, 2048)}
	sizes := []int{0}
	if n, err := dev.Read(bufs, sizes, 0); err != nil || n != 1 {
		t.Fatalf("Read = %d, %v", n, err)
	}
	if string(bufs[0][:sizes[0]]) != string(peerPkt) {
		t.Fatal("Read must skip the DNS lookup and return the peer packet")
	}

	_ = kernel.SetReadDeadline(time.Now().Add(5 * time.Second))
	reply := make([]byte, 2048)
	rn, err := kernel.Read(reply)
	if err != nil {
		t.Fatalf("no DNS reply written back to the device: %v", err)
	}
	if rn < 29 || reply[rn-1] != 0xAA || binary.BigEndian.Uint16(reply[22:24]) != 40000 {
		t.Fatalf("bad DNS reply: % x", reply[:rn])
	}
}

// The node answers SERVFAIL, not an error, for a name it has no upstream for. That must
// reach the device's resolvers; an NXDOMAIN for a tailnet name must not.
func TestAnswerDNSFallsBackWhenTheNodeAnswersServfail(t *testing.T) {
	var asked bool
	upstreamResolve = func(_ context.Context, q []byte) []byte {
		asked = true
		return dnsAnswerBytes(q, 0)
	}
	defer func() { upstreamResolve = resolveUpstream }()

	for _, tc := range []struct {
		name     string
		rcode    byte
		wantAsk  bool
		wantMark byte
	}{
		{"servfail", 2, true, 0xAA},
		{"refused", 5, true, 0xAA},
		{"nxdomain stays the node's answer", 3, false, 0xAA},
	} {
		asked = false
		node := func(_ context.Context, q []byte, _ netip.AddrPort) ([]byte, error) {
			return dnsAnswerBytes(q, tc.rcode), nil
		}
		req := dnsRequest{payload: dnsQueryBytes(4, "example.com"), srcAddr: [4]byte{100, 64, 0, 2}, srcPort: 1}
		reply := answerDNS(req, node, 1280)
		if asked != tc.wantAsk {
			t.Errorf("%s: asked the device's resolvers = %v, want %v", tc.name, asked, tc.wantAsk)
		}
		if reply == nil || reply[len(reply)-1] != tc.wantMark {
			t.Errorf("%s: bad reply % x", tc.name, reply)
		}
	}
}
