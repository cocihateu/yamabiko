// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package yamabiko

import (
	"testing"

	"github.com/AFK-in-RL/tsubasa/conf"
)

func TestForceIPv4Config(t *testing.T) {
	cases := []struct {
		name string
		raw  string
	}{
		{
			name: "dual-stack with trailing comment and route.ipv6=tunnel",
			raw: `password = "test-secret"
exits = ["main=192.0.2.1:15300"]
tun-addr = "10.9.0.2/24,fd09::2/64" # trailing comment
paths = 4

[route]
ipv6 = "tunnel"

[fec]
enabled = true

[obfs]
enabled = true
`,
		},
		{
			name: "route section without ipv6 key",
			raw: `password = "test-secret"
exits = ["main=192.0.2.1:15300"]
tun-addr = "10.9.0.2/24"

[route]
domestic = "cn"
`,
		},
		{
			name: "no route section with crlf endings",
			raw: "password = \"test-secret\"\r\n" +
				"exits = [\"main=192.0.2.1:15300\"]\r\n" +
				"tun-addr = \"10.9.0.2/24\"\r\n",
		},
		{
			name: "route.ipv6=direct rewritten to block",
			raw: `password = "test-secret"
exits = ["main=192.0.2.1:15300"]
tun-addr = "10.9.0.2/24"

[route]
ipv6 = "direct"
`,
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			out, err := forceIPv4Config([]byte(tc.raw))
			if err != nil {
				t.Fatalf("forceIPv4Config failed: %v", err)
			}
			doc, err := conf.Parse(out)
			if err != nil {
				t.Fatalf("conf.Parse failed: %v\noutput:\n%s", err, out)
			}
			if err := validateYamabikoDoc(doc); err != nil {
				t.Fatalf("validateYamabikoDoc failed: %v\noutput:\n%s", err, out)
			}
			if !blockIPv6(doc) {
				t.Fatalf("expected blockIPv6=true, got false\noutput:\n%s", out)
			}
			if carryIPv6(doc) {
				t.Fatalf("expected carryIPv6=false, got true\noutput:\n%s", out)
			}
			v4, v6 := tunAddrs(doc)
			if v4.String() != "10.9.0.2/24" {
				t.Fatalf("expected v4=10.9.0.2/24, got %v", v4)
			}
			if v6.IsValid() {
				t.Fatalf("expected no IPv6 tun address, got %v", v6)
			}
		})
	}
}
