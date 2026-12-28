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
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/config"
	"gemini-server/pkg/github"
	"gemini-server/pkg/procgroup"
)

const (
	// NodeVersion is the portable Node.js LTS runtime downloaded for Windows. rea-agents@latest requires
	// Node.js ^22.23.4 || ^24.22.1 || >=26.12.1, and DeepSeek Harness needs >=24.9.0.
	NodeVersion = "24.24.0"
	// Windows x64 Node.js LTS zip published by nodejs.org.
	nodeURL        = "https://nodejs.org/dist/v" + NodeVersion + "/node-v" + NodeVersion + "-win-x64.zip"
	maxNodeZipSize = int64(100 << 20)
	installTimeout = 30 * time.Minute
)

func toolsDir() string {
	root := config.AntiGemDataRoot()
	if root == "" {
		return ""
	}
	return filepath.Join(root, "tools")
}

func installDir() string { return filepath.Join(toolsDir(), "node-v"+NodeVersion) }

// NodeExePath returns the portable node.exe on Windows (only when it is new enough for REA's npm package),
// or the system node on other systems.
func NodeExePath() string { return nodeExePath() }

// AnyNodeExePath returns the best installed node.exe even if it is older than NodeVersion. It is for running
// already-installed tools such as rea-filter.mjs while the newer runtime is still being downloaded.
func AnyNodeExePath() string { return anyNodeExePath() }

// NpmCmdPath returns npm.cmd beside the portable Node.js executable.
func NpmCmdPath() string {
	node := anyNodeExePath()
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

// NpmCLIPath returns npm-cli.js beside the portable Node.js executable. Running `node npm-cli.js …` avoids
// Windows' direct .cmd execution problems (and shell quoting) that make `npm.cmd` calls flaky from Go.
func NpmCLIPath() string {
	node := anyNodeExePath()
	if node == "" {
		return ""
	}
	candidate := filepath.Join(filepath.Dir(node), "node_modules", "npm", "bin", "npm-cli.js")
	if info, err := os.Stat(candidate); err == nil && !info.IsDir() {
		return candidate
	}
	return ""
}

// EnsureInstalled downloads and extracts the portable Node.js runtime if it is missing or older than NodeVersion.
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
	// The versioned destination keeps an older tools/node (often locked by a running extension host) intact;
	// the new runtime goes beside it and becomes the one every caller resolves.
	if err := github.InstallZipTool(ctx, nodeURL, installDir(), maxNodeZipSize, "node-"+NodeVersion, progress); err != nil {
		return fmt.Errorf("could not install Node.js %s: %w", NodeVersion, err)
	}
	if nodeExePath() == "" {
		return fmt.Errorf("Node.js %s was extracted but a usable node.exe was not found", NodeVersion)
	}
	return nil
}

func anyNodeExePath() string {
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
	// Fast path: the pinned versioned install.
	for _, candidate := range []string{
		filepath.Join(installDir(), "node.exe"),
		filepath.Join(installDir(), "bin", "node.exe"),
	} {
		if info, err := os.Stat(candidate); err == nil && !info.IsDir() {
			return candidate
		}
	}
	// Any node-v* install, newest first.
	entries, _ := os.ReadDir(tools)
	var versioned []string
	for _, entry := range entries {
		if entry.IsDir() && strings.HasPrefix(entry.Name(), "node-v") {
			versioned = append(versioned, entry.Name())
		}
	}
	sort.Sort(sort.Reverse(sort.StringSlice(versioned)))
	for _, name := range versioned {
		for _, candidate := range []string{
			filepath.Join(tools, name, "node.exe"),
			filepath.Join(tools, name, "bin", "node.exe"),
		} {
			if info, err := os.Stat(candidate); err == nil && !info.IsDir() {
				return candidate
			}
		}
	}
	// Legacy unversioned install (22.11.0 and earlier).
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

func nodeExePath() string {
	if runtime.GOOS != "windows" {
		return anyNodeExePath()
	}
	candidate := anyNodeExePath()
	if candidate == "" {
		return ""
	}
	// Prefer the pinned versioned install without spawning it; other paths (older versioned folders or the
	// legacy tools/node folder) must actually report a version at least NodeVersion.
	if strings.HasPrefix(candidate, installDir()+string(filepath.Separator)) {
		return candidate
	}
	if nodeMeetsMinimum(candidate) {
		return candidate
	}
	return ""
}

func nodeMeetsMinimum(exe string) bool {
	version := nodeVersion(exe)
	if version == "" {
		return false
	}
	return versionAtLeast(version, NodeVersion)
}

func parseVersion(v string) ([3]int, bool) {
	v = strings.TrimPrefix(strings.TrimSpace(v), "v")
	parts := strings.Split(v, ".")
	if len(parts) < 3 {
		return [3]int{}, false
	}
	var out [3]int
	for i := 0; i < 3; i++ {
		part := parts[i]
		end := 0
		for end < len(part) && part[end] >= '0' && part[end] <= '9' {
			end++
		}
		if end == 0 {
			return [3]int{}, false
		}
		n, err := strconv.Atoi(part[:end])
		if err != nil {
			return [3]int{}, false
		}
		out[i] = n
	}
	return out, true
}

func versionAtLeast(v, min string) bool {
	a, okA := parseVersion(v)
	b, okB := parseVersion(min)
	if !okA || !okB {
		return false
	}
	for i := 0; i < 3; i++ {
		if a[i] != b[i] {
			return a[i] > b[i]
		}
	}
	return true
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
