// Package rea provisions the portable Windows REA (Reverse Engineer Anything) toolchain for AntiGem Universal PC:
// a headless Java 21 runtime, the portable Node.js runtime, rea-agents (npm), jadx-headless-mcp and apktool jars,
// the rea-mcp stdio launcher with the AntiGem tool-group filter, and its OpenCode MCP server registration.
// Downloads use the same resumable .part files as git/gh/Node so updates and retries never lose progress.
package rea

import (
	"archive/zip"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/config"
	"gemini-server/pkg/github"
	"gemini-server/pkg/noderuntime"
	"gemini-server/pkg/opencode"
	"gemini-server/pkg/procgroup"
)

const (
	scriptsBase     = "https://raw.githubusercontent.com/antigem/antigem_plugins/main/rea/skills/rea/scripts/"
	jadxVersion     = "0.8.0"
	jadxAsset       = "jadx-headless-mcp-" + jadxVersion + "-all.jar"
	jadxURL         = "https://github.com/1013503897/jadx-headless-mcp/releases/download/v" + jadxVersion + "/" + jadxAsset
	apktoolFallback = "3.0.3"
	javaURL         = "https://api.adoptium.net/v3/binary/latest/21/ga/windows/x64/jre/hotspot/normal/eclipse"
	adbURL          = "https://redirector.gvt1.com/edgedl/android/repository/platform-tools-latest-windows.zip"
	rizinVersion    = "0.9.1"
	rizinURL        = "https://github.com/rizinorg/rizin/releases/download/v" + rizinVersion + "/rizin-windows-shared64-v" + rizinVersion + ".zip"
	maxJavaZipSize  = int64(260 << 20)
	maxAdbZipSize   = int64(80 << 20)
	maxRizinZipSize = int64(180 << 20)
	maxJarSize      = int64(80 << 20)
	maxScriptSize   = int64(2 << 20)
	installTimeout  = 45 * time.Minute
	mcpServerName   = "rea"
)

// adbMirrors are tried in order: Google serves 404 to some regions (where dl.google.com is blocked or
// unavailable), while its redirector CDN and the Tencent Android SDK mirror keep serving the same archive
// without a VPN. All entries are the platform-tools-latest-windows zip for the same release stream.
var adbMirrors = []string{
	adbURL,
	"https://dl.google.com/android/repository/platform-tools-latest-windows.zip",
	"https://mirrors.cloud.tencent.com/AndroidSDK/platform-tools-latest-windows.zip",
}

// Preset component sets, mirroring rea-setup.sh's "android" and "all" groups.
var (
	AndroidComponents = []string{"java", "node", "rea", "jadx", "apktool", "launcher"}
	AllComponents     = []string{"java", "node", "rea", "jadx", "apktool", "launcher", "native", "adb", "hermes", "debug", "firmware"}
	// Optional external Windows tools that cannot be provisioned silently; status detects them on PATH.
	// (adb and rizin are bundled portably: see installAdb/installNative.)
	externalTools = map[string]string{
		"hermes":   "hbc-decompiler",
		"debug":    "gdb",
		"firmware": "binwalk",
	}
	installOrder = []string{"java", "node", "rea", "jadx", "apktool", "launcher", "native", "adb"}
)

type paths struct {
	data    string
	tools   string
	reaDir  string
	bin     string
	conf    string
	javaDir string
}

func currentPaths() (paths, error) {
	root := config.AntiGemDataRoot()
	if root == "" {
		return paths{}, errors.New("AntiGem data folder is unavailable")
	}
	tools := filepath.Join(root, "tools")
	reaDir := filepath.Join(tools, "rea")
	return paths{
		data:    root,
		tools:   tools,
		reaDir:  reaDir,
		bin:     filepath.Join(reaDir, "bin"),
		conf:    filepath.Join(root, "rea"),
		javaDir: filepath.Join(tools, "java"),
	}, nil
}

// Manager serves /api/rea/* on the bridge.
type Manager struct {
	openCode   *opencode.Manager
	mu         sync.Mutex
	installing bool
	progress   github.Progress
	errMsg     string
	gen        int
}

func NewManager(oc *opencode.Manager) *Manager { return &Manager{openCode: oc} }

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	route := strings.TrimPrefix(r.URL.Path, "/api/rea/")
	switch route {
	case "status", "progress":
		if r.Method != http.MethodGet {
			writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"success": false, "error": "Use GET"})
			return
		}
		writeJSON(w, http.StatusOK, m.status())
	case "install":
		if r.Method != http.MethodPost {
			writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"success": false, "error": "Use POST"})
			return
		}
		var body struct {
			Preset     string   `json:"preset"`
			Components []string `json:"components"`
		}
		_ = json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&body)
		components := normalizeComponents(body.Preset, body.Components)
		if len(components) == 0 {
			components = AndroidComponents
		}
		m.startInstall(components)
		writeJSON(w, http.StatusOK, m.status())
	case "tools":
		if r.Method != http.MethodGet {
			writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"success": false, "error": "Use GET"})
			return
		}
		writeJSON(w, http.StatusOK, m.toolsStatus())
	case "groups":
		p, err := currentPaths()
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"success": false, "error": err.Error()})
			return
		}
		file := filepath.Join(p.conf, "groups.json")
		if r.Method == http.MethodPut {
			data, err := io.ReadAll(io.LimitReader(r.Body, 1<<20))
			if err != nil || !json.Valid(data) {
				writeJSON(w, http.StatusOK, map[string]any{"success": false, "error": "groups.json must be valid JSON"})
				return
			}
			if err := os.MkdirAll(p.conf, 0o755); err != nil {
				writeJSON(w, http.StatusOK, map[string]any{"success": false, "error": err.Error()})
				return
			}
			if err := os.WriteFile(file, data, 0o600); err != nil {
				writeJSON(w, http.StatusOK, map[string]any{"success": false, "error": err.Error()})
				return
			}
		} else if r.Method != http.MethodGet {
			writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"success": false, "error": "Use GET or PUT"})
			return
		}
		writeJSON(w, http.StatusOK, readGroups(file))
	case "doctor":
		if r.Method != http.MethodPost && r.Method != http.MethodGet {
			writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"success": false, "error": "Use POST"})
			return
		}
		p, err := currentPaths()
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"success": false, "error": err.Error()})
			return
		}
		out, err := m.runFilter(r.Context(), p, []string{"--doctor"}, 90*time.Second)
		writeJSON(w, http.StatusOK, map[string]any{"success": err == nil, "output": out, "error": errText(err)})
	case "mcp":
		if r.Method == http.MethodDelete {
			if m.openCode == nil {
				writeJSON(w, http.StatusOK, map[string]any{"success": false, "error": "OpenCode manager unavailable"})
				return
			}
			err := m.openCode.DeleteMcp(r.Context(), mcpServerName)
			writeJSON(w, http.StatusOK, map[string]any{"success": err == nil, "error": errText(err)})
			return
		}
		if r.Method == http.MethodPost {
			p, err := currentPaths()
			if err != nil {
				writeJSON(w, http.StatusOK, map[string]any{"success": false, "error": err.Error()})
				return
			}
			if !launcherReady(p) {
				writeJSON(w, http.StatusOK, map[string]any{"success": false, "error": "Install the REA launcher first"})
				return
			}
			err = m.registerMcp(r.Context(), p)
			writeJSON(w, http.StatusOK, map[string]any{"success": err == nil, "error": errText(err)})
			return
		}
		writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"success": false, "error": "Use POST or DELETE"})
	case "uninstall":
		if r.Method != http.MethodPost {
			writeJSON(w, http.StatusMethodNotAllowed, map[string]any{"success": false, "error": "Use POST"})
			return
		}
		if m.openCode != nil {
			_ = m.openCode.DeleteMcp(r.Context(), mcpServerName)
		}
		p, err := currentPaths()
		if err != nil {
			writeJSON(w, http.StatusOK, map[string]any{"success": false, "error": err.Error()})
			return
		}
		// Java and Node.js stay: they are shared with other desktop tools.
		_ = os.RemoveAll(p.reaDir)
		writeJSON(w, http.StatusOK, map[string]any{"success": true})
	default:
		writeJSON(w, http.StatusNotFound, map[string]any{"success": false, "error": "Unknown REA endpoint"})
	}
}

func errText(err error) string {
	if err == nil {
		return ""
	}
	return err.Error()
}

func normalizeComponents(preset string, list []string) []string {
	var raw []string
	switch strings.ToLower(strings.TrimSpace(preset)) {
	case "android":
		raw = AndroidComponents
	case "all":
		raw = AllComponents
	default:
		raw = list
	}
	seen := map[string]bool{}
	var out []string
	for _, name := range raw {
		name = strings.ToLower(strings.TrimSpace(name))
		if (installOrderContains(name) || externalTools[name] != "") && !seen[name] {
			seen[name] = true
			out = append(out, name)
		}
	}
	// Always install in dependency order.
	var ordered []string
	for _, name := range installOrder {
		if seen[name] {
			ordered = append(ordered, name)
		}
	}
	for _, name := range out {
		if !installOrderContains(name) {
			ordered = append(ordered, name)
		}
	}
	return ordered
}

func installOrderContains(name string) bool {
	for _, item := range installOrder {
		if item == name {
			return true
		}
	}
	return false
}

func (m *Manager) status() map[string]any {
	p, err := currentPaths()
	if err != nil {
		return map[string]any{"success": false, "error": err.Error()}
	}
	components := map[string]bool{}
	versions := map[string]string{}
	java := javaExe(p)
	components["java"] = java != ""
	if java != "" {
		versions["java"] = toolVersion(java, []string{"-version"}, 2)
	}
	node := noderuntime.NodeExePath()
	components["node"] = node != ""
	if node != "" {
		versions["node"] = toolVersion(node, []string{"--version"}, 1)
	}
	components["rea"] = reaReady(p)
	if pkg := filepath.Join(p.reaDir, "node_modules", "rea-agents", "package.json"); pkg != "" {
		versions["rea"] = jsonField(pkg, "version")
	}
	components["jadx"] = isFile(filepath.Join(p.reaDir, "jadx-headless-mcp.jar"))
	components["apktool"] = isFile(filepath.Join(p.reaDir, "apktool.jar")) && isFile(filepath.Join(p.bin, "apktool.cmd"))
	components["launcher"] = launcherReady(p)
	if rizin := rizinExe(p); rizin != "" {
		components["native"] = true
		versions["native"] = rizin
	} else if path, err := exec.LookPath("rizin"); err == nil {
		components["native"] = true
		versions["native"] = path
	}
	if adb := adbExe(p); adb != "" {
		components["adb"] = true
		versions["adb"] = adb
	} else if path, err := exec.LookPath("adb"); err == nil {
		components["adb"] = true
		versions["adb"] = path
	}
	for name, bin := range externalTools {
		if path, err := exec.LookPath(bin); err == nil {
			components[name] = true
			versions[name] = path
		}
	}
	m.mu.Lock()
	installing, progress, errMsg := m.installing, m.progress, m.errMsg
	m.mu.Unlock()
	resp := map[string]any{
		"success":        true,
		"components":     components,
		"versions":       versions,
		"groups":         readGroups(filepath.Join(p.conf, "groups.json")),
		"installed":      components["java"] && components["node"] && components["rea"] && components["jadx"] && components["apktool"] && components["launcher"],
		"installing":     installing,
		"mcp_registered": m.mcpRegistered(p),
		"mode":           "lazy",
		"paths": map[string]string{
			"tools": p.reaDir, "conf": p.conf, "groups": filepath.Join(p.conf, "groups.json"),
		},
	}
	if progress != (github.Progress{}) {
		resp["progress"] = &progress
	}
	if errMsg != "" {
		resp["error"] = errMsg
	}
	return resp
}

func (m *Manager) toolsStatus() map[string]any {
	p, err := currentPaths()
	if err != nil {
		return map[string]any{"success": false, "error": err.Error()}
	}
	file := filepath.Join(p.conf, "tools.json")
	data, err := os.ReadFile(file)
	if err != nil {
		return map[string]any{"success": false, "error": "Tool list not generated yet", "tools": []any{}}
	}
	var tools []any
	if json.Unmarshal(data, &tools) != nil {
		var wrapper struct {
			Tools []any `json:"tools"`
		}
		if json.Unmarshal(data, &wrapper) == nil {
			tools = wrapper.Tools
		}
	}
	return map[string]any{"success": true, "tools": tools, "count": len(tools)}
}

func (m *Manager) mcpRegistered(p paths) bool {
	if m.openCode == nil {
		return false
	}
	return m.openCode.HasMcp(mcpServerName)
}

func (m *Manager) startInstall(components []string) {
	m.mu.Lock()
	if m.installing {
		m.mu.Unlock()
		return
	}
	m.gen++
	gen := m.gen
	m.installing = true
	m.errMsg = ""
	m.progress = github.Progress{Stage: "starting", Tool: "rea"}
	m.mu.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), installTimeout)
	go func() {
		defer cancel()
		m.runInstall(ctx, gen, components)
	}()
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
	m.errMsg = errText(err)
}

func (m *Manager) runInstall(ctx context.Context, gen int, components []string) {
	if runtime.GOOS != "windows" {
		m.finish(gen, errors.New("The portable REA toolchain is installed only on Windows"))
		return
	}
	p, err := currentPaths()
	if err != nil {
		m.finish(gen, err)
		return
	}
	for _, dir := range []string{p.reaDir, p.bin, p.conf} {
		if err := os.MkdirAll(dir, 0o755); err != nil {
			m.finish(gen, err)
			return
		}
	}
	report := func(p github.Progress) { m.setProgress(gen, p) }
	selected := map[string]bool{}
	for _, name := range components {
		selected[name] = true
	}
	for idx, step := range installOrder {
		if !selected[step] {
			continue
		}
		percent := idx * 100 / len(installOrder)
		report(github.Progress{Stage: step, Tool: "rea", Percent: percent})
		if err := m.installStep(ctx, p, step, report); err != nil {
			m.finish(gen, fmt.Errorf("%s: %w", step, err))
			return
		}
	}
	// Refresh the registered MCP server so it picks up the current Node.js path and lazy mode (for example
	// after installing just the Node.js component).
	if m.openCode != nil && launcherReady(p) && m.mcpRegistered(p) {
		_ = m.registerMcp(ctx, p)
	}
	// External optional tools (objdump, hermes-dec, gdb, binwalk) are never a hard failure: they are installed
	// outside AntiGem and the Settings page explains it. Presets install every portable component they include.
	report(github.Progress{Stage: "checking", Tool: "rea", Percent: 100})
	m.finish(gen, nil)
}

// SyncMcp refreshes the registered OpenCode MCP server with the current launcher environment (for example
// after an update changes REA_MODE to the low-context lazy mode) without registering it again.
func (m *Manager) SyncMcp() {
	if m.openCode == nil {
		return
	}
	p, err := currentPaths()
	if err != nil || !launcherReady(p) || !m.openCode.HasMcp(mcpServerName) {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	_ = m.registerMcp(ctx, p)
}

func (m *Manager) installStep(ctx context.Context, p paths, step string, report github.ProgressFunc) error {
	switch step {
	case "java":
		if javaExe(p) != "" {
			return nil
		}
		if err := github.InstallZipTool(ctx, javaURL, p.javaDir, maxJavaZipSize, "rea-java", report); err != nil {
			return err
		}
		if javaExe(p) == "" {
			return errors.New("java.exe was not found in the extracted runtime")
		}
		return nil
	case "node":
		return noderuntime.EnsureInstalled(ctx, report)
	case "rea":
		return m.installRea(ctx, p, report)
	case "jadx":
		return m.installJar(ctx, jadxURL, filepath.Join(p.reaDir, jadxAsset), filepath.Join(p.reaDir, "jadx-headless-mcp.jar"), "rea-jadx", report)
	case "apktool":
		return m.installApktool(ctx, p, report)
	case "launcher":
		return m.installLauncher(ctx, p, report)
	case "native":
		return m.installNative(ctx, p, report)
	case "adb":
		return m.installAdb(ctx, p, report)
	}
	return fmt.Errorf("unknown step %q", step)
}

func (m *Manager) installRea(ctx context.Context, p paths, report github.ProgressFunc) error {
	if reaReady(p) {
		return nil
	}
	// Even when only this component is requested, make sure the portable Node.js is the current one:
	// rea-agents@latest refuses older releases (the 22.11.0 runtime shipped in 1.0.11–1.0.13 cannot install it).
	if err := noderuntime.EnsureInstalled(ctx, report); err != nil {
		return err
	}
	node := noderuntime.NodeExePath()
	if node == "" {
		return errors.New("Node.js runtime is required to install rea-agents")
	}
	args := []string{"install", "-g", "rea-agents@latest", "--prefix", p.reaDir, "--no-fund", "--no-audit"}
	var cmd *exec.Cmd
	if cli := noderuntime.NpmCLIPath(); cli != "" {
		// Running npm's JavaScript entry point with node.exe avoids Windows' unreliable direct .cmd execution.
		cmd = exec.CommandContext(ctx, node, append([]string{cli}, args...)...)
	} else if npm := noderuntime.NpmCmdPath(); npm != "" {
		cmd = exec.CommandContext(ctx, "cmd.exe", append([]string{"/C", npm}, args...)...)
	} else {
		return errors.New("npm was not found beside the portable Node.js runtime")
	}
	cmd.Env = append(os.Environ(),
		"PATH="+filepath.Dir(node)+string(os.PathListSeparator)+os.Getenv("PATH"),
		"npm_config_prefix="+p.reaDir,
	)
	procgroup.HideConsole(cmd)
	out, err := cmd.CombinedOutput()
	if err != nil {
		message := strings.TrimSpace(string(out))
		if len(message) > 1800 {
			message = message[len(message)-1800:]
		}
		return fmt.Errorf("npm install rea-agents failed: %s", message)
	}
	if !reaReady(p) {
		return errors.New("npm finished but rea-agents or its rea.cmd shim is missing")
	}
	return nil
}

func (m *Manager) installNative(ctx context.Context, p paths, report github.ProgressFunc) error {
	if rizinExe(p) != "" {
		return nil
	}
	dest := filepath.Join(p.reaDir, "rizin")
	if err := github.InstallZipTool(ctx, rizinURL, dest, maxRizinZipSize, "rea-rizin", report); err != nil {
		return fmt.Errorf("could not install rizin: %w", err)
	}
	if rizinExe(p) == "" {
		return errors.New("rizin was extracted but rizin.exe was not found")
	}
	return nil
}

func (m *Manager) installAdb(ctx context.Context, p paths, report github.ProgressFunc) error {
	if adbExe(p) != "" {
		return nil
	}
	dest := filepath.Join(p.reaDir, "adb")
	var failures []string
	for _, url := range adbMirrors {
		if err := ctx.Err(); err != nil {
			return err
		}
		err := github.InstallZipTool(ctx, url, dest, maxAdbZipSize, "rea-adb", report)
		if err == nil {
			if adbExe(p) != "" {
				return nil
			}
			err = errors.New("extracted but adb.exe was not found")
		}
		failures = append(failures, url+": "+err.Error())
	}
	return fmt.Errorf("could not install Android platform-tools (adb/fastboot) from any mirror: %s", strings.Join(failures, "; "))
}

func (m *Manager) installJar(ctx context.Context, url, cachePath, dest, kind string, report github.ProgressFunc) error {
	if isFile(dest) {
		return nil
	}
	if err := github.DownloadResumable(ctx, url, cachePath, maxJarSize, kind, report, validZip); err != nil {
		return err
	}
	data, err := os.ReadFile(cachePath)
	if err != nil {
		return err
	}
	tmp := dest + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return err
	}
	_ = os.Remove(dest)
	return os.Rename(tmp, dest)
}

func (m *Manager) installApktool(ctx context.Context, p paths, report github.ProgressFunc) error {
	jar := filepath.Join(p.reaDir, "apktool.jar")
	shim := filepath.Join(p.bin, "apktool.cmd")
	if isFile(jar) && isFile(shim) {
		return nil
	}
	version := latestApktoolVersion(ctx)
	url := "https://github.com/iBotPeaches/Apktool/releases/download/v" + version + "/apktool_" + version + ".jar"
	if err := m.installJar(ctx, url, filepath.Join(p.reaDir, "apktool-"+version+".jar"), jar, "rea-apktool", report); err != nil {
		return err
	}
	java := javaExe(p)
	if java == "" {
		return errors.New("Java is required for apktool; install the 'java' step first")
	}
	content := "@echo off\r\n\"" + java + "\" -jar \"" + jar + "\" %*\r\n"
	if err := os.WriteFile(shim, []byte(content), 0o644); err != nil {
		return err
	}
	return nil
}

func (m *Manager) installLauncher(ctx context.Context, p paths, report github.ProgressFunc) error {
	if err := noderuntime.EnsureInstalled(ctx, report); err != nil {
		return err
	}
	filterPath := filepath.Join(p.reaDir, "rea-filter.mjs")
	groupsPath := filepath.Join(p.reaDir, "groups.default.json")
	if err := github.DownloadResumable(ctx, scriptsBase+"rea-filter.mjs", filterPath, maxScriptSize, "rea-filter", report, nil); err != nil {
		return err
	}
	if err := github.DownloadResumable(ctx, scriptsBase+"groups.default.json", groupsPath, maxScriptSize, "rea-groups", report, validJSON); err != nil {
		return err
	}
	// The upstream filter spawns "rea" via Unix PATH lookup. On Windows it must launch rea.cmd through cmd.exe.
	data, err := os.ReadFile(filterPath)
	if err != nil {
		return err
	}
	text := string(data)
	text = strings.ReplaceAll(text, `spawn("rea", args, { stdio: ["pipe", "pipe", "inherit"] })`,
		`spawn("rea.cmd", args, { stdio: ["pipe", "pipe", "inherit"], shell: true })`)
	text = strings.ReplaceAll(text, `spawn("rea", ["doctor", ...process.argv.slice(3)], { stdio: "inherit" })`,
		`spawn("rea.cmd", ["doctor", ...process.argv.slice(3)], { stdio: "inherit", shell: true })`)
	if err := os.WriteFile(filterPath, []byte(text), 0o644); err != nil {
		return err
	}
	env := m.launcherEnv(p)
	reaMcp := "@echo off\r\n" + envBlock(env) +
		"\"" + noderuntime.NodeExePath() + "\" \"" + filterPath + "\" %*\r\n"
	if err := os.WriteFile(filepath.Join(p.bin, "rea-mcp.cmd"), []byte(reaMcp), 0o644); err != nil {
		return err
	}
	reaShell := "@echo off\r\n" + envBlock(env) +
		"\"" + reaCmdPath(p) + "\" %*\r\n"
	if err := os.WriteFile(filepath.Join(p.bin, "rea-shell.cmd"), []byte(reaShell), 0o644); err != nil {
		return err
	}
	userGroups := filepath.Join(p.conf, "groups.json")
	if !isFile(userGroups) {
		if defaults, err := os.ReadFile(groupsPath); err == nil {
			_ = os.WriteFile(userGroups, defaults, 0o644)
		}
	}
	if m.openCode != nil {
		if err := m.registerMcp(ctx, p); err != nil {
			return fmt.Errorf("could not register REA in OpenCode: %w", err)
		}
	}
	// Refresh tools.json best effort: a network or REA CLI hiccup should not fail the launcher install.
	_, _ = m.listTools(ctx, p)
	return nil
}

func envBlock(env map[string]string) string {
	keys := make([]string, 0, len(env))
	for k := range env {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	var buf strings.Builder
	for _, k := range keys {
		buf.WriteString("set \"")
		buf.WriteString(k)
		buf.WriteString("=")
		buf.WriteString(strings.ReplaceAll(env[k], `"`, `""`))
		buf.WriteString("\"\r\n")
	}
	return buf.String()
}

func (m *Manager) launcherEnv(p paths) map[string]string {
	groups := "all"
	if data, err := os.ReadFile(filepath.Join(p.conf, "groups.json")); err == nil {
		var parsed struct {
			DefaultSelection []string `json:"defaultSelection"`
		}
		if json.Unmarshal(data, &parsed) == nil && len(parsed.DefaultSelection) > 0 {
			groups = strings.Join(parsed.DefaultSelection, ",")
		}
	}
	node := noderuntime.AnyNodeExePath()
	parts := []string{}
	if node != "" {
		parts = append(parts, filepath.Dir(node))
	}
	parts = append(parts, p.reaDir, p.bin, filepath.Join(p.reaDir, "adb"), filepath.Join(p.reaDir, "rizin", "bin"))
	if java := javaExe(p); java != "" {
		parts = append(parts, filepath.Dir(java))
	}
	parts = append(parts, os.Getenv("PATH"))
	return map[string]string{
		"PATH":              strings.Join(parts, string(os.PathListSeparator)),
		"HOME":              p.data,
		"REA_GROUPS":        groups,
		"REA_MODE":          "lazy",
		"REA_DIRECT_GROUPS": "",
		"REA_GROUPS_FILE":   filepath.Join(p.conf, "groups.json"),
		"REA_JADX_MCP_JAR":  filepath.Join(p.reaDir, "jadx-headless-mcp.jar"),
		"REA_APKTOOL_COMMAND": filepath.Join(p.bin, "apktool.cmd"),
		"REA_MCP_OUTPUT_SCHEMA_PROFILE": "off",
	}
}

func (m *Manager) registerMcp(ctx context.Context, p paths) error {
	if m.openCode == nil {
		return nil
	}
	node := noderuntime.AnyNodeExePath()
	filter := filepath.Join(p.reaDir, "rea-filter.mjs")
	if node == "" || !isFile(filter) {
		return errors.New("Node.js and rea-filter.mjs are required")
	}
	cfg := map[string]any{
		"type":        "local",
		"enabled":     true,
		"command":     []string{node, filter},
		"environment": m.launcherEnv(p),
	}
	return m.openCode.PutMcp(ctx, mcpServerName, cfg)
}

func (m *Manager) runFilter(ctx context.Context, p paths, args []string, timeout time.Duration) (string, error) {
	node := noderuntime.AnyNodeExePath()
	filter := filepath.Join(p.reaDir, "rea-filter.mjs")
	if node == "" || !isFile(filter) {
		return "", errors.New("Install the REA launcher first")
	}
	cctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	cmd := exec.CommandContext(cctx, node, append([]string{filter}, args...)...)
	cmd.Env = os.Environ()
	for k, v := range m.launcherEnv(p) {
		cmd.Env = append(cmd.Env, k+"="+v)
	}
	procgroup.HideConsole(cmd)
	out, err := cmd.CombinedOutput()
	return strings.TrimSpace(string(out)), err
}

func (m *Manager) listTools(ctx context.Context, p paths) (string, error) {
	out, err := m.runFilter(ctx, p, []string{"--list-tools"}, 90*time.Second)
	if err != nil {
		return out, err
	}
	tmp := filepath.Join(p.conf, "tools.json.part")
	if err := os.WriteFile(tmp, []byte(out), 0o644); err != nil {
		return out, err
	}
	_ = os.Remove(filepath.Join(p.conf, "tools.json"))
	return out, os.Rename(tmp, filepath.Join(p.conf, "tools.json"))
}

func readGroups(file string) map[string]any {
	data, err := os.ReadFile(file)
	if err != nil {
		return map[string]any{"defaultSelection": []string{}, "groups": []any{}}
	}
	var out map[string]any
	if json.Unmarshal(data, &out) != nil {
		return map[string]any{"defaultSelection": []string{}, "groups": []any{}}
	}
	return out
}

func latestApktoolVersion(ctx context.Context) string {
	client := &http.Client{Timeout: 15 * time.Second}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://api.github.com/repos/iBotPeaches/Apktool/releases/latest", nil)
	if err != nil {
		return apktoolFallback
	}
	req.Header.Set("User-Agent", "AntiGem-Universal-PC")
	resp, err := client.Do(req)
	if err != nil {
		return apktoolFallback
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return apktoolFallback
	}
	var body struct {
		TagName string `json:"tag_name"`
	}
	if json.NewDecoder(io.LimitReader(resp.Body, 1<<16)).Decode(&body) != nil {
		return apktoolFallback
	}
	v := strings.TrimPrefix(strings.TrimSpace(body.TagName), "v")
	if !regexp.MustCompile(`^\d+\.\d+\.\d+`).MatchString(v) {
		return apktoolFallback
	}
	return v
}

func javaExe(p paths) string {
	if _, err := os.Stat(p.javaDir); err != nil {
		return ""
	}
	var found string
	_ = filepath.WalkDir(p.javaDir, func(path string, d os.DirEntry, err error) error {
		if err != nil || found != "" || d.IsDir() {
			return nil
		}
		base := strings.ToLower(d.Name())
		if base == "java.exe" && strings.EqualFold(filepath.Base(filepath.Dir(path)), "bin") {
			found = path
		}
		return nil
	})
	return found
}

func reaCmdPath(p paths) string {
	for _, candidate := range []string{
		filepath.Join(p.reaDir, "rea.cmd"),
		filepath.Join(p.reaDir, "node_modules", ".bin", "rea.cmd"),
	} {
		if isFile(candidate) {
			return candidate
		}
	}
	return ""
}

func reaReady(p paths) bool {
	return reaCmdPath(p) != "" && isFile(filepath.Join(p.reaDir, "node_modules", "rea-agents", "package.json"))
}

func rizinExe(p paths) string {
	for _, candidate := range []string{
		filepath.Join(p.reaDir, "rizin", "bin", "rizin.exe"),
		filepath.Join(p.reaDir, "rizin", "rizin.exe"),
	} {
		if isFile(candidate) {
			return candidate
		}
	}
	return ""
}

func adbExe(p paths) string {
	for _, candidate := range []string{
		filepath.Join(p.reaDir, "adb", "adb.exe"),
		filepath.Join(p.reaDir, "adb", "platform-tools", "adb.exe"),
	} {
		if isFile(candidate) {
			return candidate
		}
	}
	return ""
}

func launcherReady(p paths) bool {
	return isFile(filepath.Join(p.reaDir, "rea-filter.mjs")) &&
		isFile(filepath.Join(p.bin, "rea-mcp.cmd")) &&
		isFile(filepath.Join(p.conf, "groups.json"))
}

func toolVersion(bin string, args []string, line int) string {
	ctx, cancel := context.WithTimeout(context.Background(), 6*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, bin, args...)
	procgroup.HideConsole(cmd)
	out, err := cmd.CombinedOutput()
	if err != nil {
		return ""
	}
	lines := strings.Split(strings.TrimSpace(string(out)), "\n")
	if line-1 < len(lines) {
		return strings.TrimSpace(lines[line-1])
	}
	return ""
}

func jsonField(file, key string) string {
	data, err := os.ReadFile(file)
	if err != nil {
		return ""
	}
	var obj map[string]any
	if json.Unmarshal(data, &obj) != nil {
		return ""
	}
	s, _ := obj[key].(string)
	return s
}

func isFile(path string) bool {
	info, err := os.Stat(path)
	return err == nil && !info.IsDir() && info.Size() > 0
}

func validZip(path string) error {
	reader, err := zip.OpenReader(path)
	if err != nil {
		return err
	}
	_ = reader.Close()
	return nil
}

func validJSON(path string) error {
	data, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	if !bytes.Contains(bytes.TrimSpace(data), []byte("{")) || !json.Valid(data) {
		return errors.New("invalid JSON")
	}
	return nil
}
