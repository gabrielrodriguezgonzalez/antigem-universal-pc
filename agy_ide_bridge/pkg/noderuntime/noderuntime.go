// Package noderuntime provisions the portable Node.js runtime used on Windows by the desktop app to run
// the browser-extension host (plugin MCP tools and skills). It installs into %LOCALAPPDATA%\AntiGem\tools\node
// using the same resumable ZIP downloader as the portable git and gh tools, so partial downloads survive
// retries and app updates.
package noderuntime

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/config"
	"gemini-server/pkg/github"
	"gemini-server/pkg/procgroup"
)

const (
	NodeVersion = "22.11.0"
	// Windows x64 Node.js LTS zip published by nodejs.org.
	nodeURL        = "https://nodejs.org/dist/v" + NodeVersion + "/node-v" + NodeVersion + "-win-x64.zip"
	maxNodeZipSize = int64(80 << 20)
	installTimeout = 30 * time.Minute
)

func toolsDir() string {
	root := config.AntiGemDataRoot()
	if root == "" {
		return ""
	}
	return filepath.Join(root, "tools")
}

// NodeExePath returns the portable node.exe on Windows, or the system node on other systems.
func NodeExePath() string { return nodeExePath() }

// NpmCmdPath returns npm.cmd beside the portable Node.js executable.
func NpmCmdPath() string {
	node := nodeExePath()
	if node == "" {
		return ""
	}
	name := "npm"
	if runtime.GOOS == "windows" {
		name = "npm.cmd"
	}
	candidate := filepath.Join(filepath.Dir(node), name)
	if _, err := os.Stat(candidate); err == nil {
		return candidate
	}
	return ""
}

// EnsureInstalled downloads and extracts the portable Node.js runtime if it is missing.
func EnsureInstalled(ctx context.Context, progress github.ProgressFunc) error {
	if nodeExePath() != "" {
		return nil
	}
	if runtime.GOOS != "windows" {
		return errors.New("The portable Node.js runtime is installed only on Windows")
	}
	if toolsDir() == "" {
		return errors.New("AntiGem data folder is unavailable")
	}
	if err := github.InstallZipTool(ctx, nodeURL, filepath.Join(toolsDir(), "node"), maxNodeZipSize, "node", progress); err != nil {
		return fmt.Errorf("could not install Node.js: %w", err)
	}
	if nodeExePath() == "" {
		return errors.New("Node.js was extracted but node.exe was not found")
	}
	return nil
}

func nodeExePath() string {
	if runtime.GOOS != "windows" {
		if p, err := exec.LookPath("node"); err == nil {
			return p
		}
		return ""
	}
	tools := toolsDir()
	if tools == "" {
		return ""
	}
	for _, candidate := range []string{
		filepath.Join(tools, "node", "node.exe"),
		filepath.Join(tools, "node", "bin", "node.exe"),
	} {
		if info, err := os.Stat(candidate); err == nil && !info.IsDir() {
			return candidate
		}
	}
	return ""
}

type toolStatus struct {
	Installed bool   `json:"installed"`
	Path      string `json:"path,omitempty"`
	Version   string `json:"version,omitempty"`
}

// Manager serves /api/node/status and /api/node/install for the desktop extension runtime.
type Manager struct {
	mu         sync.Mutex
	installing bool
	progress   github.Progress
	errMsg     string
	gen        int
}

func NewManager() *Manager { return &Manager{} }

func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	route := strings.TrimPrefix(r.URL.Path, "/api/node/")
	switch route {
	case "status":
		if r.Method != http.MethodGet {
			writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"success": false, "error": "Use GET for /api/node/status"})
			return
		}
		writeJSON(w, http.StatusOK, m.status())
	case "install":
		if r.Method != http.MethodPost {
			writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"success": false, "error": "Use POST for /api/node/install"})
			return
		}
		m.startInstall()
		writeJSON(w, http.StatusOK, m.status())
	default:
		writeJSON(w, http.StatusNotFound, map[string]any{"success": false, "error": "Unknown Node endpoint"})
	}
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

func (m *Manager) status() map[string]any {
	if node := nodeExePath(); node != "" {
		version := nodeVersion(node)
		return map[string]any{
			"success":   true,
			"installed": true,
			"path":      node,
			"version":   version,
		}
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	resp := map[string]any{
		"success":    true,
		"installed":  false,
		"installing": m.installing,
	}
	if m.progress != (github.Progress{}) {
		p := m.progress
		resp["progress"] = &p
	}
	if m.errMsg != "" {
		resp["error"] = m.errMsg
	}
	return resp
}

func nodeVersion(bin string) string {
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, bin, "--version")
	procgroup.HideConsole(cmd)
	out, err := cmd.Output()
	if err != nil {
		return ""
	}
	return strings.TrimSpace(string(out))
}

func (m *Manager) startInstall() {
	if nodeExePath() != "" {
		return
	}
	m.mu.Lock()
	if m.installing {
		m.mu.Unlock()
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), installTimeout)
	m.gen++
	gen := m.gen
	m.installing = true
	m.errMsg = ""
	m.progress = github.Progress{Stage: "checking", Tool: "node"}
	m.mu.Unlock()
	go m.runInstall(ctx, cancel, gen)
}

func (m *Manager) setProgress(gen int, p github.Progress) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.gen == gen {
		m.progress = p
	}
}

func (m *Manager) finish(gen int, err error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.gen != gen {
		return
	}
	m.installing = false
	m.progress = github.Progress{}
	if err != nil {
		m.errMsg = err.Error()
	} else {
		m.errMsg = ""
	}
}

func (m *Manager) runInstall(ctx context.Context, cancel context.CancelFunc, gen int) {
	defer cancel()
	if runtime.GOOS != "windows" {
		m.finish(gen, errors.New("The portable Node.js runtime is installed only on Windows"))
		return
	}
	if toolsDir() == "" {
		m.finish(gen, errors.New("AntiGem data folder is unavailable"))
		return
	}
	progress := func(p github.Progress) { m.setProgress(gen, p) }
	if err := EnsureInstalled(ctx, progress); err != nil {
		m.finish(gen, err)
		return
	}
	m.setProgress(gen, github.Progress{Stage: "checking", Tool: "node", Percent: 100})
	m.finish(gen, nil)
}
