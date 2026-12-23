// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package mobile

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"os"
	"sync"
	"sync/atomic"
	"time"

	"github.com/AFK-in-RL/tsubasa/relay"
	"github.com/AFK-in-RL/yamabiko/internal/yamabiko"
)

// fdDevice implements relay.PacketIO over a TUN file descriptor supplied by
// Android's VpnService.Builder.establish().detachFd(). Because the tunnel
// settings (address, prefix, MTU, DNS) are only known once RunTunnel starts,
// the file descriptor is attached after StartTunnelDeferred returns.
type fdDevice struct {
	mu        sync.Mutex
	file      atomic.Pointer[os.File]
	closed    bool
	ready     chan struct{}
	readyOnce sync.Once
	rbuf      []byte
}

func newFDDevice() *fdDevice {
	return &fdDevice{
		ready: make(chan struct{}),
		rbuf:  make([]byte, 65536),
	}
}

func (d *fdDevice) markReady() {
	d.readyOnce.Do(func() { close(d.ready) })
}

// Attach adopts fd as the backing TUN file descriptor. It takes ownership of
// fd and closes it on error.
func (d *fdDevice) Attach(fd int) error {
	if fd < 0 {
		return errors.New("invalid tun file descriptor")
	}
	d.mu.Lock()
	if d.closed || d.file.Load() != nil {
		wasClosed := d.closed
		d.mu.Unlock()
		closeFD(fd)
		if wasClosed {
			return errors.New("tunnel device is already closed")
		}
		return errors.New("tun file descriptor is already attached")
	}
	f, err := openTunFD(fd)
	if err != nil {
		d.mu.Unlock()
		return err
	}
	d.file.Store(f)
	d.markReady()
	d.mu.Unlock()
	return nil
}

func (d *fdDevice) ReadPacket() ([]byte, error) {
	<-d.ready
	f := d.file.Load()
	if f == nil {
		return nil, io.EOF
	}
	n, err := f.Read(d.rbuf)
	if err != nil {
		return nil, err
	}
	if n == 0 {
		return nil, relay.ErrNoPacket
	}
	out := make([]byte, n)
	copy(out, d.rbuf[:n])
	return out, nil
}

func (d *fdDevice) WritePacket(pkt []byte) error {
	if len(pkt) == 0 {
		return nil
	}
	f := d.file.Load()
	if f == nil {
		return nil
	}
	_, err := f.Write(pkt)
	if errors.Is(err, os.ErrClosed) {
		return nil
	}
	return err
}

func (d *fdDevice) Close() error {
	d.mu.Lock()
	d.closed = true
	d.markReady()
	f := d.file.Swap(nil)
	d.mu.Unlock()
	if f != nil {
		return f.Close()
	}
	return nil
}

// StartTunnelDeferred starts yamabiko.RunTunnel without a packet flow callback
// or an open TUN file descriptor yet, returning the TunnelSettings JSON so the
// Android VpnService can build the TUN interface and then pass its detached fd
// to AttachTunnelFd.
func StartTunnelDeferred(config, stateDir string) (string, error) {
	return StartTunnelDeferredWithOptions(config, stateDir, false)
}

// StartTunnelDeferredWithOptions is StartTunnelDeferred with optional
// runtime overrides (ipv4Only blocks IPv6 and strips any IPv6 tunnel address
// without modifying the saved configuration).
func StartTunnelDeferredWithOptions(config, stateDir string, ipv4Only bool) (string, error) {
	return StartTunnelDeferredWithSettings(config, stateDir, ipv4Only, false)
}

// StartTunnelDeferredWithSettings is StartTunnelDeferred with optional
// runtime overrides (ipv4Only blocks IPv6 and strips any IPv6 tunnel address;
// verbose enables relay/calibration debug logging).
func StartTunnelDeferredWithSettings(config, stateDir string, ipv4Only, verbose bool) (string, error) {
	tunnel.Lock()
	if tunnel.cancel != nil {
		tunnel.Unlock()
		return "", errors.New("a tunnel is running already: stop it first")
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	dev := newFDDevice()
	tunnel.cancel, tunnel.done, tunnel.in, tunnel.fdDev, tunnel.run, tunnel.lastErr = cancel, done, nil, dev, nil, ""
	tunnel.Unlock()

	type up struct {
		settings yamabiko.TunnelSettings
		run      *yamabiko.Tunnel
	}
	ready := make(chan up, 1)
	failed := make(chan error, 1)
	go func() {
		err := yamabiko.RunTunnel(ctx, []byte(config), dev, yamabiko.TunnelOptions{StateDir: stateDir, IPv4Only: ipv4Only, ClientSplit: true, Verbose: verbose},
			func(s yamabiko.TunnelSettings, t *yamabiko.Tunnel) { ready <- up{s, t} })
		_ = dev.Close()
		tunnel.Lock()
		if tunnel.done == done { // not stopped and started again meanwhile
			tunnel.cancel, tunnel.in, tunnel.fdDev, tunnel.run = nil, nil, nil, nil
			if err != nil {
				tunnel.lastErr = err.Error()
			}
		}
		tunnel.Unlock()
		failed <- err
		close(done)
	}()

	select {
	case u := <-ready:
		tunnel.Lock()
		if tunnel.done == done {
			tunnel.run = u.run
		}
		tunnel.Unlock()
		b, err := json.Marshal(u.settings)
		if err != nil {
			_ = dev.Close()
			cancel()
			<-done
			return "", err
		}
		return string(b), nil
	case err := <-failed:
		_ = dev.Close()
		if err == nil {
			err = errors.New("the tunnel ended before it was up")
		}
		return "", err
	case <-time.After(startWait):
		_ = dev.Close()
		cancel()
		<-done
		return "", errors.New("the tunnel did not come up in " + startWait.String())
	}
}

// AttachTunnelFd hands a detached TUN file descriptor to the tunnel started
// with StartTunnelDeferred. Ownership of fd transfers to Go; it is closed on
// error or when the tunnel stops.
func AttachTunnelFd(fd int32) error {
	tunnel.Lock()
	dev := tunnel.fdDev
	tunnel.Unlock()
	if dev == nil {
		closeFD(int(fd))
		return errors.New("no tunnel is waiting for a file descriptor")
	}
	return dev.Attach(int(fd))
}
