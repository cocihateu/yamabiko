// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package yamabiko

import (
	"encoding/binary"
	"net/netip"
	"sort"
	"sync"
	"time"

	"github.com/AFK-in-RL/yamabiko/internal/names"
)

type trackedFlowKey struct {
	proto   uint8
	srcPort uint16
	dst     netip.Addr
	dstPort uint16
}

type flowEntry struct {
	proto      string
	local      string
	remote     string
	dst        netip.Addr
	route      string
	upBytes    uint64
	downBytes  uint64
	lastSeenMs int64
	closed     bool
}

const (
	defaultMaxTrackedFlows = 256
	closedFlowRetentionMs  = 30_000
	openFlowRetentionMs    = 120_000
	activeFlowWindowMs     = 30_000
)

// flowTracker records live TCP/UDP flows passing through RunTunnel so mobile
// platforms (where reading /proc/net/tcp is restricted) can serve /connections.
type flowTracker struct {
	mu    sync.Mutex
	flows map[trackedFlowKey]*flowEntry
	max   int
	now   func() time.Time
}

func newFlowTracker(max int) *flowTracker {
	if max <= 0 {
		max = defaultMaxTrackedFlows
	}
	return &flowTracker{
		flows: make(map[trackedFlowKey]*flowEntry),
		max:   max,
		now:   time.Now,
	}
}

func protoName(proto uint8) string {
	if proto == 6 {
		return "tcp"
	}
	return "udp"
}

func parseFlowPacket(pkt []byte) (proto uint8, src, dst netip.Addr, srcPort, dstPort uint16, finOrRst bool, ok bool) {
	if len(pkt) < 20 {
		return 0, netip.Addr{}, netip.Addr{}, 0, 0, false, false
	}
	switch pkt[0] >> 4 {
	case 4:
		ihl := int(pkt[0]&0x0f) * 4
		if ihl < 20 || len(pkt) < ihl+4 {
			return 0, netip.Addr{}, netip.Addr{}, 0, 0, false, false
		}
		proto = pkt[9]
		if proto != 6 && proto != 17 {
			return 0, netip.Addr{}, netip.Addr{}, 0, 0, false, false
		}
		src = netip.AddrFrom4([4]byte(pkt[12:16]))
		dst = netip.AddrFrom4([4]byte(pkt[16:20]))
		srcPort = binary.BigEndian.Uint16(pkt[ihl : ihl+2])
		dstPort = binary.BigEndian.Uint16(pkt[ihl+2 : ihl+4])
		if proto == 6 && len(pkt) >= ihl+14 && (pkt[ihl+13]&0x05) != 0 {
			finOrRst = true
		}
		return proto, src, dst, srcPort, dstPort, finOrRst, true
	case 6:
		if len(pkt) < 44 {
			return 0, netip.Addr{}, netip.Addr{}, 0, 0, false, false
		}
		proto = pkt[6]
		if proto != 6 && proto != 17 {
			return 0, netip.Addr{}, netip.Addr{}, 0, 0, false, false
		}
		src = netip.AddrFrom16([16]byte(pkt[8:24]))
		dst = netip.AddrFrom16([16]byte(pkt[24:40]))
		srcPort = binary.BigEndian.Uint16(pkt[40:42])
		dstPort = binary.BigEndian.Uint16(pkt[42:44])
		if proto == 6 && len(pkt) >= 54 && (pkt[53]&0x05) != 0 {
			finOrRst = true
		}
		return proto, src, dst, srcPort, dstPort, finOrRst, true
	default:
		return 0, netip.Addr{}, netip.Addr{}, 0, 0, false, false
	}
}

func formatAddrPort(ip netip.Addr, port uint16) string {
	return netip.AddrPortFrom(ip, port).String()
}

func (t *flowTracker) RecordOutbound(pkt []byte, route string) {
	proto, src, dst, srcPort, dstPort, finOrRst, ok := parseFlowPacket(pkt)
	if !ok {
		return
	}
	if proto == 17 && dstPort == 53 {
		// Skip ephemeral DNS lookups; domain decisions are served by /names.
		return
	}
	nowMs := t.now().UnixMilli()
	k := trackedFlowKey{proto: proto, srcPort: srcPort, dst: dst, dstPort: dstPort}

	t.mu.Lock()
	defer t.mu.Unlock()

	if e, exists := t.flows[k]; exists {
		e.upBytes += uint64(len(pkt))
		if route != "" {
			e.route = route
		}
		e.lastSeenMs = nowMs
		if finOrRst {
			e.closed = true
		}
		return
	}

	if len(t.flows) >= t.max {
		t.evictOneLocked()
	}
	t.flows[k] = &flowEntry{
		proto:      protoName(proto),
		local:      formatAddrPort(src, srcPort),
		remote:     formatAddrPort(dst, dstPort),
		dst:        dst,
		route:      route,
		upBytes:    uint64(len(pkt)),
		lastSeenMs: nowMs,
		closed:     finOrRst,
	}
}

func (t *flowTracker) RecordInbound(pkt []byte) {
	proto, src, _, srcPort, dstPort, finOrRst, ok := parseFlowPacket(pkt)
	if !ok {
		return
	}
	if proto == 17 && srcPort == 53 {
		return
	}
	nowMs := t.now().UnixMilli()
	// Inbound src == outbound dst, inbound dstPort == outbound srcPort.
	k := trackedFlowKey{proto: proto, srcPort: dstPort, dst: src, dstPort: srcPort}

	t.mu.Lock()
	defer t.mu.Unlock()

	e, exists := t.flows[k]
	if !exists {
		return
	}
	e.downBytes += uint64(len(pkt))
	e.lastSeenMs = nowMs
	if finOrRst {
		e.closed = true
	}
}

func (t *flowTracker) evictOneLocked() {
	var victim trackedFlowKey
	hasVictim := false
	victimClosed := false
	var victimMs int64

	for k, e := range t.flows {
		if !hasVictim ||
			(e.closed && !victimClosed) ||
			(e.closed == victimClosed && e.lastSeenMs < victimMs) {
			victim = k
			hasVictim = true
			victimClosed = e.closed
			victimMs = e.lastSeenMs
		}
	}
	if hasVictim {
		delete(t.flows, victim)
	}
}

func (t *flowTracker) Snapshot(desk *names.Desk) []connView {
	ipToHost := map[string]string{}
	if desk != nil {
		for _, dec := range desk.Recent() {
			if dec.Name == "" {
				continue
			}
			for _, addr := range dec.Addrs {
				if _, exists := ipToHost[addr]; !exists {
					ipToHost[addr] = dec.Name
				}
			}
		}
	}

	nowMs := t.now().UnixMilli()

	t.mu.Lock()
	out := make([]connView, 0, len(t.flows))
	for k, e := range t.flows {
		ageMs := nowMs - e.lastSeenMs
		if (e.closed && ageMs > closedFlowRetentionMs) || (!e.closed && ageMs > openFlowRetentionMs) {
			delete(t.flows, k)
			continue
		}
		dstStr := e.dst.String()
		host := ipToHost[dstStr]
		out = append(out, connView{
			Proto:      e.proto,
			Local:      e.local,
			Remote:     e.remote,
			Host:       host,
			Route:      e.route,
			UpBytes:    e.upBytes,
			DownBytes:  e.downBytes,
			LastSeenMs: e.lastSeenMs,
			Active:     !e.closed && ageMs < activeFlowWindowMs,
		})
	}
	t.mu.Unlock()

	sort.Slice(out, func(i, j int) bool {
		if out[i].LastSeenMs != out[j].LastSeenMs {
			return out[i].LastSeenMs > out[j].LastSeenMs
		}
		return out[i].Remote < out[j].Remote
	})
	return out
}

// flowTrackRouter observes outbound packets routed into the proxy tunnel
// without altering routing decisions.
type flowTrackRouter struct {
	tracker *flowTracker
	route   string
}

func (r *flowTrackRouter) RouteOutbound(pkt []byte) bool {
	if r.tracker != nil {
		r.tracker.RecordOutbound(pkt, r.route)
	}
	return true
}

func (r *flowTrackRouter) RouteInbound([]byte) bool { return true }
