package tsengine

import (
	"context"
	"encoding/binary"
	"net"
	"net/netip"
	"sync/atomic"
	"time"
)

// The VPN points the device's DNS at the node's MagicDNS address, so every app's
// lookups reach the tun. Android cannot split DNS by domain, which makes that the
// only way to resolve tailnet names system-wide, but the node library, given a tun
// on Android, has no way to read the device's own resolvers: its resolver answers
// tailnet names and fails everything else. So lookups for ordinary sites and mail
// servers must not be left to it. This file answers them instead.
//
// Each lookup goes to the node's resolver first, which covers MagicDNS, split DNS
// and any global nameservers the tailnet itself configures. Only when that fails
// does it go to the device's own resolvers, the ones the device would have used
// without the VPN.

// magicDNSAddr is the well-known address of the node's resolver.
var magicDNSAddr = netip.AddrFrom4([4]byte{100, 100, 100, 100})

const (
	dnsPort           = 53
	dnsNodeTimeout    = 3 * time.Second
	dnsUpstreamTimout = 4 * time.Second
	ipv4HeaderLen     = 20
	udpHeaderLen      = 8
	dnsHeaderLen      = 12
	rcodeServFail     = 2
	rcodeRefused      = 5
)

// dnsQuerier answers one wire-format DNS query, as the node's resolver does.
type dnsQuerier func(ctx context.Context, query []byte, from netip.AddrPort) ([]byte, error)

// systemDNS holds the device's own resolvers, as last reported by the host through
// the network source. Package level because the network source is too.
var systemDNS atomic.Pointer[[]netip.Addr]

func setSystemDNS(addrs []netip.Addr) {
	systemDNS.Store(&addrs)
}

func systemResolvers() []netip.Addr {
	if p := systemDNS.Load(); p != nil {
		return *p
	}
	return nil
}

// dnsRequest is a DNS query parsed out of a raw IPv4 packet.
type dnsRequest struct {
	src     netip.AddrPort
	srcPort uint16
	payload []byte
	srcAddr [4]byte
}

// parseDNSQuery reports whether pkt is an unfragmented IPv4 UDP datagram to the
// node's resolver on port 53, and returns it if so. Anything else, including
// everything bound for a peer, is left alone.
func parseDNSQuery(pkt []byte) (dnsRequest, bool) {
	var r dnsRequest
	if len(pkt) < ipv4HeaderLen+udpHeaderLen+dnsHeaderLen || pkt[0]>>4 != 4 {
		return r, false
	}
	ihl := int(pkt[0]&0x0f) * 4
	if ihl < ipv4HeaderLen || len(pkt) < ihl+udpHeaderLen+dnsHeaderLen {
		return r, false
	}
	if pkt[9] != 17 { // UDP
		return r, false
	}
	if binary.BigEndian.Uint16(pkt[6:8])&0x3fff != 0 { // fragment
		return r, false
	}
	var dst [4]byte
	copy(dst[:], pkt[16:20])
	if netip.AddrFrom4(dst) != magicDNSAddr {
		return r, false
	}
	udp := pkt[ihl:]
	if binary.BigEndian.Uint16(udp[2:4]) != dnsPort {
		return r, false
	}
	n := int(binary.BigEndian.Uint16(udp[4:6]))
	if n < udpHeaderLen+dnsHeaderLen || n > len(udp) {
		return r, false
	}
	// A response or other non-query opcode is not ours to answer.
	if udp[udpHeaderLen+2]&0x80 != 0 {
		return r, false
	}
	copy(r.srcAddr[:], pkt[12:16])
	r.srcPort = binary.BigEndian.Uint16(udp[0:2])
	r.src = netip.AddrPortFrom(netip.AddrFrom4(r.srcAddr), r.srcPort)
	// Copied: the caller reuses pkt's buffer as soon as this returns.
	r.payload = append([]byte(nil), udp[udpHeaderLen:n]...)
	return r, true
}

// buildDNSReply wraps a DNS response in an IPv4/UDP packet from the node's resolver
// back to the app that asked.
func buildDNSReply(req dnsRequest, dns []byte) []byte {
	total := ipv4HeaderLen + udpHeaderLen + len(dns)
	p := make([]byte, total)
	p[0] = 0x45
	binary.BigEndian.PutUint16(p[2:4], uint16(total))
	p[6] = 0x40 // don't fragment
	p[8] = 64
	p[9] = 17
	copy(p[12:16], magicDNSAddr.AsSlice())
	copy(p[16:20], req.srcAddr[:])
	binary.BigEndian.PutUint16(p[10:12], ipChecksum(p[:ipv4HeaderLen]))
	binary.BigEndian.PutUint16(p[20:22], dnsPort)
	binary.BigEndian.PutUint16(p[22:24], req.srcPort)
	binary.BigEndian.PutUint16(p[24:26], uint16(udpHeaderLen+len(dns)))
	// A zero UDP checksum is valid over IPv4 and means "none".
	copy(p[ipv4HeaderLen+udpHeaderLen:], dns)
	return p
}

func ipChecksum(h []byte) uint16 {
	var sum uint32
	for i := 0; i+1 < len(h); i += 2 {
		sum += uint32(h[i])<<8 | uint32(h[i+1])
	}
	for sum>>16 != 0 {
		sum = sum&0xffff + sum>>16
	}
	return ^uint16(sum)
}

// questionEnd returns the offset just past the first question of a DNS message, or
// 0 if the message is malformed.
func questionEnd(msg []byte) int {
	if len(msg) < dnsHeaderLen || binary.BigEndian.Uint16(msg[4:6]) < 1 {
		return 0
	}
	i := dnsHeaderLen
	for {
		if i >= len(msg) {
			return 0
		}
		l := int(msg[i])
		if l == 0 {
			i++
			break
		}
		if l&0xc0 != 0 { // compression pointers do not occur in a question
			return 0
		}
		i += 1 + l
	}
	if i+4 > len(msg) {
		return 0
	}
	return i + 4
}

// failureReply is a SERVFAIL answering query, or nil if query is malformed.
func failureReply(query []byte) []byte {
	end := questionEnd(query)
	if end == 0 {
		return nil
	}
	out := append([]byte(nil), query[:end]...)
	out[2] = 0x80 | query[2]&0x01 // QR, keeping RD
	out[3] = 0x80 | 2             // RA, SERVFAIL
	for i := 6; i < 12; i++ {
		out[i] = 0
	}
	return out
}

// truncatedReply is an empty answer with the TC bit set, telling the app to retry
// over TCP, for an answer too large to return in one tun packet.
func truncatedReply(resp []byte) []byte {
	end := questionEnd(resp)
	if end == 0 {
		return nil
	}
	out := append([]byte(nil), resp[:end]...)
	out[2] |= 0x02 // TC
	for i := 6; i < 12; i++ {
		out[i] = 0
	}
	return out
}

// resolveUpstream sends query to all of the device's own resolvers at once and returns the
// first answer. The device can be on several networks at the same moment (Wi-Fi and cellular),
// and a resolver on the one that is not carrying traffic never answers, so asking them one
// after another can spend the whole time budget before reaching one that works. Resolvers
// inside the tailnet's address range are skipped: a query to one would only come back
// through the tun.
func resolveUpstream(ctx context.Context, query []byte) []byte {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()
	answers := make(chan []byte)
	n := 0
	for _, ns := range systemResolvers() {
		if ns.Is4() && tailnetCGNAT.Contains(ns) {
			continue
		}
		n++
		go func() {
			select {
			case answers <- askResolver(ctx, ns, query):
			case <-ctx.Done():
			}
		}()
	}
	for ; n > 0; n-- {
		select {
		case out := <-answers:
			if out != nil {
				return out
			}
		case <-ctx.Done():
			return nil
		}
	}
	return nil
}

var tailnetCGNAT = netip.MustParsePrefix("100.64.0.0/10")

func askResolver(ctx context.Context, ns netip.Addr, query []byte) []byte {
	ctx, cancel := context.WithTimeout(ctx, dnsUpstreamTimout)
	defer cancel()
	var d net.Dialer
	c, err := d.DialContext(ctx, "udp", netip.AddrPortFrom(ns, dnsPort).String())
	if err != nil {
		return nil
	}
	defer c.Close()
	if dl, ok := ctx.Deadline(); ok {
		_ = c.SetDeadline(dl)
	}
	if _, err := c.Write(query); err != nil {
		return nil
	}
	buf := make([]byte, 4096)
	for {
		n, err := c.Read(buf)
		if err != nil {
			return nil
		}
		// Ignore anything that is not the answer to this query.
		if n >= dnsHeaderLen && buf[0] == query[0] && buf[1] == query[1] && buf[2]&0x80 != 0 {
			return append([]byte(nil), buf[:n]...)
		}
	}
}

// upstreamResolve is a variable so tests can stand in for the device's resolvers.
var upstreamResolve = resolveUpstream

// answerDNS produces the response packet for req, or nil to send nothing.
func answerDNS(req dnsRequest, node dnsQuerier, mtu int) []byte {
	resp := queryNode(req, node)
	if resp == nil {
		ctx, cancel := context.WithTimeout(context.Background(), dnsUpstreamTimout)
		resp = upstreamResolve(ctx, req.payload)
		cancel()
	}
	if resp == nil {
		resp = failureReply(req.payload)
	}
	if resp == nil {
		return nil
	}
	if ipv4HeaderLen+udpHeaderLen+len(resp) > mtu {
		if resp = truncatedReply(resp); resp == nil {
			return nil
		}
	}
	return buildDNSReply(req, resp)
}

func queryNode(req dnsRequest, node dnsQuerier) []byte {
	if node == nil {
		return nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), dnsNodeTimeout)
	defer cancel()
	out, err := node(ctx, req.payload, req.src)
	if err != nil || len(out) < dnsHeaderLen {
		return nil
	}
	// With no upstream resolver to forward a name to, the node answers SERVFAIL rather than
	// returning an error. NXDOMAIN and the like are real answers (a tailnet name that does
	// not exist); SERVFAIL and REFUSED mean the node could not answer at all.
	if rcode := out[3] & 0x0f; rcode == rcodeServFail || rcode == rcodeRefused {
		return nil
	}
	return out
}
