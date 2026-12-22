// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

//go:build unix

package mobile

import (
	"bytes"
	"errors"
	"io"
	"testing"
	"time"

	"golang.org/x/sys/unix"
)

func TestFDDeviceAttachReadWriteClose(t *testing.T) {
	fds, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_DGRAM, 0)
	if err != nil {
		t.Fatalf("Socketpair: %v", err)
	}
	peerFD := fds[1]
	t.Cleanup(func() { _ = unix.Close(peerFD) })

	dev := newFDDevice()
	readRes := make(chan struct {
		pkt []byte
		err error
	}, 1)

	// Start reading before attaching the file descriptor.
	go func() {
		pkt, err := dev.ReadPacket()
		readRes <- struct {
			pkt []byte
			err error
		}{pkt, err}
	}()

	if err := dev.Attach(fds[0]); err != nil {
		t.Fatalf("Attach: %v", err)
	}

	inPkt := []byte("hello-from-tun")
	if _, err := unix.Write(peerFD, inPkt); err != nil {
		t.Fatalf("peer write: %v", err)
	}

	select {
	case r := <-readRes:
		if r.err != nil {
			t.Fatalf("ReadPacket error: %v", r.err)
		}
		if !bytes.Equal(r.pkt, inPkt) {
			t.Fatalf("ReadPacket got %q, want %q", r.pkt, inPkt)
		}
	case <-time.After(time.Second):
		t.Fatal("ReadPacket timed out after Attach")
	}

	// Write direction back to peer.
	outPkt := []byte("hello-to-tun")
	if err := dev.WritePacket(outPkt); err != nil {
		t.Fatalf("WritePacket: %v", err)
	}
	buf := make([]byte, 128)
	n, err := unix.Read(peerFD, buf)
	if err != nil {
		t.Fatalf("peer read: %v", err)
	}
	if !bytes.Equal(buf[:n], outPkt) {
		t.Fatalf("peer got %q, want %q", buf[:n], outPkt)
	}

	// Close must immediately unblock a pending ReadPacket.
	unblock := make(chan error, 1)
	go func() {
		_, err := dev.ReadPacket()
		unblock <- err
	}()
	time.Sleep(20 * time.Millisecond)
	if err := dev.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}
	select {
	case err := <-unblock:
		if err == nil {
			t.Fatal("expected error from blocked ReadPacket after Close")
		}
	case <-time.After(time.Second):
		t.Fatal("ReadPacket stayed blocked after Close")
	}

	// WritePacket after Close should return nil cleanly.
	if err := dev.WritePacket(outPkt); err != nil {
		t.Fatalf("WritePacket after Close returned error: %v", err)
	}
}

func TestFDDeviceCloseBeforeAttach(t *testing.T) {
	dev := newFDDevice()
	readErr := make(chan error, 1)
	go func() {
		_, err := dev.ReadPacket()
		readErr <- err
	}()

	time.Sleep(20 * time.Millisecond)
	if err := dev.Close(); err != nil {
		t.Fatalf("Close: %v", err)
	}
	select {
	case err := <-readErr:
		if !errors.Is(err, io.EOF) {
			t.Fatalf("ReadPacket got err=%v, want io.EOF", err)
		}
	case <-time.After(time.Second):
		t.Fatal("ReadPacket stayed blocked after Close before Attach")
	}

	fds, err := unix.Socketpair(unix.AF_UNIX, unix.SOCK_DGRAM, 0)
	if err != nil {
		t.Fatalf("Socketpair: %v", err)
	}
	t.Cleanup(func() { _ = unix.Close(fds[1]) })

	// Attach takes ownership of fds[0] and closes it on error.
	if err := dev.Attach(fds[0]); err == nil {
		t.Fatal("expected Attach on closed device to fail")
	}
}
