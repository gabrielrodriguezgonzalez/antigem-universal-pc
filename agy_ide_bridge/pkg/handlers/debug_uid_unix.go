//go:build !windows

package handlers

import "os"

func debugUID() int { return os.Getuid() }
