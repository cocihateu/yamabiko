// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package yamabiko

import (
	"encoding/binary"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"testing"
	"time"
)

func makeIPv4Packet(proto uint8, src, dst netip.Addr, srcPort, dstPort uint16, tcpFlags uint8, payloadLen int) []byte {
	l4Len := 8
	if proto == 6 {
		l4Len = 20
	}
	pkt := make([]byte, 20+l4Len+payloadLen)
	pkt[0] = 0x45
	binary.BigEndian.PutUint16(pkt[2:4], uint16(len(pkt)))
	pkt[9] = proto
	s := src.As4()
	d := dst.As4()
	copy(pkt[12:16], s[:])
	copy(pkt[16:20], d[:])
	binary.BigEndian.PutUint16(pkt[20:22], srcPort)
	binary.BigEndian.PutUint16(pkt[22:24], dstPort)
	if proto == 6 {
		pkt[32] = 0x50
		pkt[33] = tcpFlags
	}
	return pkt
}

func makeIPv6Packet(proto uint8, src, dst netip.Addr, srcPort, dstPort uint16, tcpFlags uint8, payloadLen int) []byte {
	l4Len := 8
	if proto == 6 {
		l4Len = 20
	}
	pkt := make([]byte, 40+l4Len+payloadLen)
	pkt[0] = 0x60
	binary.BigEndian.PutUint16(pkt[4:6], uint16(l4Len+payloadLen))
	pkt[6] = proto
	s := src.As16()
	d := dst.As16()
	copy(pkt[8:24], s[:])
	copy(pkt[24:40], d[:])
	binary.BigEndian.PutUint16(pkt[40:42], srcPort)
	binary.BigEndian.PutUint16(pkt[42:44], dstPort)
	if proto == 6 {
		pkt[52] = 0x50
		pkt[53] = tcpFlags
	}
	return pkt
}

func TestFlowTracker(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	ft := newFlowTracker(2)
	ft.now = func() time.Time { return now }

	client4 := netip.MustParseAddr("10.9.0.2")
	dstTCP := netip.MustParseAddr("1.1.1.1")
	dstUDP := netip.MustParseAddr("8.8.8.8")
	dnsIP := netip.MustParseAddr("223.5.5.5")

	// IPv4 TCP outbound ("proxy") + inbound matching + FIN closing
	outTCP := makeIPv4Packet(6, client4, dstTCP, 50001, 443, 0x02, 10)
	inTCP := makeIPv4Packet(6, dstTCP, client4, 443, 50001, 0x10, 20)
	finTCP := makeIPv4Packet(6, dstTCP, client4, 443, 50001, 0x01, 0)
	ft.RecordOutbound(outTCP, "proxy")
	ft.RecordInbound(inTCP)

	// UDP port 53 must be skipped
	ft.RecordOutbound(makeIPv4Packet(17, client4, dnsIP, 51000, 53, 0, 12), "direct")

	// IPv4 UDP outbound ("direct") + inbound matching
	now = now.Add(time.Second)
	outUDP := makeIPv4Packet(17, client4, dstUDP, 50002, 443, 0, 30)
	inUDP := makeIPv4Packet(17, dstUDP, client4, 443, 50002, 0, 40)
	ft.RecordOutbound(outUDP, "direct")
	ft.RecordInbound(inUDP)

	snap := ft.Snapshot(nil)
	if len(snap) != 2 {
		t.Fatalf("got %d flows, want 2", len(snap))
	}
	if snap[0].Proto != "udp" || snap[0].Route != "direct" || snap[0].UpBytes != uint64(len(outUDP)) || snap[0].DownBytes != uint64(len(inUDP)) || !snap[0].Active {
		t.Fatalf("unexpected udp flow: %+v", snap[0])
	}
	if snap[1].Proto != "tcp" || snap[1].Route != "proxy" || snap[1].UpBytes != uint64(len(outTCP)) || snap[1].DownBytes != uint64(len(inTCP)) || !snap[1].Active {
		t.Fatalf("unexpected tcp flow: %+v", snap[1])
	}

	// Mark TCP flow closed via FIN and verify eviction prefers closed flow when adding IPv6 flow
	ft.RecordInbound(finTCP)
	now = now.Add(time.Second)
	client6 := netip.MustParseAddr("fd09::2")
	dst6 := netip.MustParseAddr("2606:4700::1111")
	out6 := makeIPv6Packet(6, client6, dst6, 50003, 443, 0x02, 16)
	in6 := makeIPv6Packet(6, dst6, client6, 443, 50003, 0x10, 32)
	ft.RecordOutbound(out6, "proxy")
	ft.RecordInbound(in6)

	snap = ft.Snapshot(nil)
	if len(snap) != 2 {
		t.Fatalf("after eviction got %d flows, want 2", len(snap))
	}
	if snap[0].Remote != "[2606:4700::1111]:443" || snap[0].UpBytes != uint64(len(out6)) || snap[0].DownBytes != uint64(len(in6)) {
		t.Fatalf("unexpected ipv6 flow: %+v", snap[0])
	}
	if snap[1].Proto != "udp" || snap[1].Route != "direct" {
		t.Fatalf("expected open udp flow to survive eviction, got: %+v", snap[1])
	}

	// Verify newControl /connections serves tracked flows when flows != nil
	h := newControl(nil, nil, "", nil, nil, nil, ft, nil)
	req := httptest.NewRequest(http.MethodGet, "http://127.0.0.1/connections", nil)
	req.RemoteAddr = "127.0.0.1:0"
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("/connections status = %d, body = %s", rec.Code, rec.Body.String())
	}
	var got []connView
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
		t.Fatalf("decode /connections: %v", err)
	}
	if len(got) != 2 || got[0].Remote != "[2606:4700::1111]:443" {
		t.Fatalf("unexpected /connections payload: %+v", got)
	}
}
