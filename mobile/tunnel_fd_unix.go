// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

//go:build unix

package mobile

import (
	"os"

	"golang.org/x/sys/unix"
)

// openTunFD switches fd to non-blocking mode before wrapping it in an *os.File
// so Go registers it with its netpoller and Close immediately unblocks Read.
// On error, fd is closed before returning.
func openTunFD(fd int) (*os.File, error) {
	if err := unix.SetNonblock(fd, true); err != nil {
		_ = unix.Close(fd)
		return nil, err
	}
	return os.NewFile(uintptr(fd), "tun"), nil
}

func closeFD(fd int) {
	_ = unix.Close(fd)
}
