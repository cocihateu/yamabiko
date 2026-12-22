// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

//go:build !unix

package mobile

import (
	"errors"
	"os"
)

func openTunFD(_ int) (*os.File, error) {
	return nil, errors.New("tun file descriptor is only supported on unix systems")
}

func closeFD(_ int) {}
