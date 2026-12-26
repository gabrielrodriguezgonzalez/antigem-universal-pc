package github

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"sync"
	"time"

	"gemini-server/pkg/config"
)

// Manager serves the /api/github/ routes used by AntiGem Universal PC: the GitHub sign-in with a personal
// access token (kept in Windows Credential Manager), the portable git/gh tools and cloning/syncing repositories.
type Manager struct {
	projectsBase string
	loginMu      sync.Mutex
	gitMu        sync.Mutex

	installMu       sync.Mutex
	installingTools bool
	installProgress Progress
	installError    string
	installCancel   context.CancelFunc
	installGen      int
}

func NewManager(projectsBase string) *Manager {
	base := strings.TrimSpace(projectsBase)
	if base == "" {
		base = config.LoadConfig().ProjectsBaseDir
	}
	return &Manager{projectsBase: base}
}

type toolStatus struct {
	Installed bool   `json:"installed"`
	Path      string `json:"path,omitempty"`
	Version   string `json:"version,omitempty"`
}

type gitIdentity struct {
	Name   string `json:"name"`
	Email  string `json:"email"`
	Helper bool   `json:"helper"`
}

type statusResponse struct {
	Success     bool        `json:"success"`
	SignedIn    bool        `json:"signedIn"`
	TokenStored bool        `json:"tokenStored"`
	Account     *Account    `json:"account"`
	Scopes      string      `json:"scopes"`
	Git         toolStatus  `json:"git"`
	Gh          toolStatus  `json:"gh"`
	Identity    gitIdentity `json:"identity"`
	ProjectsDir     string      `json:"projectsDir"`
	Platform        string      `json:"platform"`
	InstallingTools bool        `json:"installingTools"`
	Progress        *Progress   `json:"progress,omitempty"`
	ToolsError      string      `json:"toolsError,omitempty"`
	Error           string      `json:"error,omitempty"`
	Code            string      `json:"code,omitempty"`
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

func respondError(w http.ResponseWriter, code, message string) {
	writeJSON(w, http.StatusOK, map[string]any{
		"success": false,
		"code":    code,
		"error":   message,
	})
}

func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	route := strings.TrimPrefix(r.URL.Path, "/api/github/")
	switch route {
	case "status":
		if r.Method != http.MethodGet {
			respondError(w, "method", "Use GET for /api/github/status")
			return
		}
		m.handleStatus(w, r)
	case "login":
		if r.Method != http.MethodPost {
			respondError(w, "method", "Use POST for /api/github/login")
			return
		}
		m.handleLogin(w, r)
	case "logout":
		if r.Method != http.MethodPost {
			respondError(w, "method", "Use POST for /api/github/logout")
			return
		}
		m.handleLogout(w, r)
	case "repos":
		if r.Method != http.MethodGet {
			respondError(w, "method", "Use GET for /api/github/repos")
			return
		}
		m.handleRepos(w, r)
	case "clone":
		if r.Method != http.MethodPost {
			respondError(w, "method", "Use POST for /api/github/clone")
			return
		}
		m.handleClone(w, r)
	case "sync":
		if r.Method != http.MethodPost {
			respondError(w, "method", "Use POST for /api/github/sync")
			return
		}
		m.handleSync(w, r)
	case "install":
		if r.Method != http.MethodPost {
			respondError(w, "method", "Use POST for /api/github/install")
			return
		}
		m.handleInstall(w, r)
	default:
		writeJSON(w, http.StatusNotFound, map[string]any{"success": false, "error": "Unknown GitHub endpoint"})
	}
}

func (m *Manager) handleStatus(w http.ResponseWriter, r *http.Request) {
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	status := m.buildStatus(ctx)
	// A stored account whose portable tools are missing (for example after closing the app mid-install) resumes
	// the download automatically until it is done or fails.
	if !status.InstallingTools && status.ToolsError == "" && status.TokenStored && status.SignedIn &&
		status.Account != nil && (!status.Git.Installed || !status.Gh.Installed || !status.Identity.Helper) {
		if token, err := readGitHubToken(); err == nil && token != "" {
			m.startToolsInstall(*status.Account)
			status = m.buildStatus(ctx)
		}
	}
	writeJSON(w, http.StatusOK, status)
}

func (m *Manager) snapshotInstall() (bool, *Progress, string) {
	m.installMu.Lock()
	defer m.installMu.Unlock()
	var p *Progress
	if m.installProgress != (Progress{}) {
		copied := m.installProgress
		p = &copied
	}
	return m.installingTools, p, m.installError
}

func (m *Manager) setInstallProgress(gen int, p Progress) {
	m.installMu.Lock()
	defer m.installMu.Unlock()
	if m.installGen != gen {
		return
	}
	m.installProgress = p
}

func (m *Manager) isInstallingTools() bool {
	m.installMu.Lock()
	defer m.installMu.Unlock()
	return m.installingTools
}

func (m *Manager) startToolsInstall(account Account) bool {
	m.installMu.Lock()
	if m.installingTools {
		m.installMu.Unlock()
		return false
	}
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Minute)
	m.installGen++
	gen := m.installGen
	m.installCancel = cancel
	m.installingTools = true
	m.installError = ""
	m.installProgress = Progress{Stage: "checking"}
	m.installMu.Unlock()
	go m.runToolsInstall(ctx, cancel, gen, account)
	return true
}

func (m *Manager) runToolsInstall(ctx context.Context, cancel context.CancelFunc, gen int, account Account) {
	defer func() {
		cancel()
		m.installMu.Lock()
		if m.installGen == gen && m.installCancel != nil {
			m.installCancel = nil
		}
		m.installMu.Unlock()
	}()
	progress := func(p Progress) { m.setInstallProgress(gen, p) }
	token, tokenErr := readGitHubToken()
	if tokenErr != nil || token == "" {
		m.finishToolsInstall(gen, errors.New("No GitHub token is stored in Windows Credential Manager."))
		return
	}
	gitExe, _, err := ensureTools(ctx, progress)
	if err != nil {
		m.finishToolsInstall(gen, fmt.Errorf("Could not install the portable tools: %w", err))
		return
	}
	m.setInstallProgress(gen, Progress{Stage: "configuring"})
	if err := configureGit(ctx, gitExe, account); err != nil {
		m.finishToolsInstall(gen, err)
		return
	}
	if token, err = readGitHubToken(); err != nil || token == "" {
		m.finishToolsInstall(gen, errors.New("No GitHub token is stored in Windows Credential Manager."))
		return
	}
	if err := configureGh(account.Login, token); err != nil {
		m.finishToolsInstall(gen, err)
		return
	}
	m.installMu.Lock()
	if m.installGen == gen {
		m.installingTools = false
		m.installProgress = Progress{}
		m.installError = ""
	}
	m.installMu.Unlock()
}

func (m *Manager) finishToolsInstall(gen int, err error) {
	message := ""
	if err != nil {
		message = err.Error()
	}
	m.installMu.Lock()
	if m.installGen == gen {
		m.installingTools = false
		m.installProgress = Progress{}
		m.installError = message
	}
	m.installMu.Unlock()
}

func (m *Manager) stopToolsInstall() {
	m.installMu.Lock()
	if m.installCancel != nil {
		m.installCancel()
		m.installCancel = nil
	}
	m.installGen++
	m.installingTools = false
	m.installProgress = Progress{}
	m.installError = ""
	m.installMu.Unlock()
}

func (m *Manager) buildStatus(ctx context.Context) statusResponse {
	installing, progress, toolsError := m.snapshotInstall()
	response := statusResponse{
		Success:         true,
		ProjectsDir:     m.projectsBase,
		Platform:        runtime.GOOS,
		InstallingTools: installing,
		Progress:        progress,
		ToolsError:      toolsError,
	}
	if token, err := readGitHubToken(); err == nil && token != "" {
		response.TokenStored = true
	}
	cached := loadCachedGitHub()
	if response.TokenStored && cached.Account != nil {
		response.SignedIn = true
		response.Account = cached.Account
		response.Scopes = cached.Scopes
	}
	gitExe := resolveGitExe()
	if gitExe != "" {
		response.Git = toolStatus{Installed: true, Path: gitExe, Version: toolVersion(ctx, gitExe, "--version")}
	}
	ghExe := resolveGhExe()
	if ghExe != "" {
		response.Gh = toolStatus{Installed: true, Path: ghExe, Version: toolVersion(ctx, ghExe, "--version")}
	}
	if gitExe != "" {
		env := gitEnv()
		name := runCommand(ctx, gitExe, []string{"config", "--global", "--get", "user.name"}, "", env).stdout
		email := runCommand(ctx, gitExe, []string{"config", "--global", "--get", "user.email"}, "", env).stdout
		helper := false
		if entries := runCommand(ctx, gitExe, []string{"config", "--global", "--get-all", "credential.https://github.com.helper"}, "", env); entries.err == nil {
			helper = strings.Contains(entries.stdout, "git-credential")
		}
		response.Identity = gitIdentity{
			Name:   strings.TrimSpace(name),
			Email:  strings.TrimSpace(email),
			Helper: helper,
		}
	}
	return response
}

func (m *Manager) handleLogin(w http.ResponseWriter, r *http.Request) {
	m.loginMu.Lock()
	defer m.loginMu.Unlock()
	ctx, cancel := context.WithTimeout(r.Context(), 60*time.Second)
	defer cancel()
	token, err := readGitHubToken()
	if err != nil || token == "" {
		respondError(w, "no_token", "No GitHub token is stored in Windows Credential Manager.")
		return
	}
	account, scopes, err := fetchAccount(ctx, token)
	if err != nil {
		var apiErr *apiError
		if errors.As(err, &apiErr) && apiErr.status == http.StatusUnauthorized {
			_ = deleteGitHubToken()
			respondError(w, "invalid_token", "GitHub rejected the token. It may be expired or revoked.")
			return
		}
		code := "network"
		if errors.As(err, &apiErr) {
			code = apiErr.code
			if code == "" {
				code = "github_api_error"
			}
		}
		respondError(w, code, err.Error())
		return
	}
	if err := configureGh(account.Login, token); err != nil {
		respondError(w, "gh_config", err.Error())
		return
	}
	cached := cachedGitHub{
		Account:   &account,
		Scopes:    scopes,
		UpdatedAt: time.Now().UTC().Format(time.RFC3339),
	}
	if err := saveCachedGitHub(cached); err != nil {
		respondError(w, "cache", err.Error())
		return
	}
	// Signing in finishes immediately; installing the portable tools (first time: portable Git and gh) happens
	// in the background and is reported through /api/github/status so the UI can show live progress.
	m.startToolsInstall(account)
	writeJSON(w, http.StatusOK, m.buildStatus(ctx))
}

func (m *Manager) handleInstall(w http.ResponseWriter, r *http.Request) {
	m.loginMu.Lock()
	defer m.loginMu.Unlock()
	ctx, cancel := context.WithTimeout(r.Context(), 60*time.Second)
	defer cancel()
	token, err := readGitHubToken()
	if err != nil || token == "" {
		respondError(w, "no_token", "No GitHub token is stored in Windows Credential Manager.")
		return
	}
	cached := loadCachedGitHub()
	var account Account
	if cached.Account != nil {
		account = *cached.Account
	} else {
		var scopes string
		account, scopes, err = fetchAccount(ctx, token)
		if err != nil {
			var apiErr *apiError
			if errors.As(err, &apiErr) && apiErr.status == http.StatusUnauthorized {
				_ = deleteGitHubToken()
				respondError(w, "invalid_token", "GitHub rejected the token. It may be expired or revoked.")
				return
			}
			code := "network"
			if errors.As(err, &apiErr) {
				code = apiErr.code
				if code == "" {
					code = "github_api_error"
				}
			}
			respondError(w, code, err.Error())
			return
		}
		_ = saveCachedGitHub(cachedGitHub{Account: &account, Scopes: scopes, UpdatedAt: time.Now().UTC().Format(time.RFC3339)})
	}
	m.installMu.Lock()
	if m.installingTools {
		m.installMu.Unlock()
		writeJSON(w, http.StatusOK, m.buildStatus(ctx))
		return
	}
	m.installError = ""
	m.installMu.Unlock()
	m.startToolsInstall(account)
	writeJSON(w, http.StatusOK, m.buildStatus(ctx))
}

func (m *Manager) handleLogout(w http.ResponseWriter, r *http.Request) {
	m.loginMu.Lock()
	defer m.loginMu.Unlock()
	m.stopToolsInstall()
	cached := loadCachedGitHub()
	_ = deleteGitHubToken()
	if cached.Account != nil {
		_ = deleteGhToken(cached.Account.Login)
	}
	_ = removeGhHost()
	deleteCachedGitHub()
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	writeJSON(w, http.StatusOK, m.buildStatus(ctx))
}

func (m *Manager) handleRepos(w http.ResponseWriter, r *http.Request) {
	token, err := readGitHubToken()
	if err != nil || token == "" {
		respondError(w, "no_token", "Sign in to GitHub first.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 2*time.Minute)
	defer cancel()
	repos, err := fetchRepos(ctx, token)
	if err != nil {
		code := "network"
		var apiErr *apiError
		if errors.As(err, &apiErr) {
			code = apiErr.code
			if code == "" {
				code = "github_api_error"
			}
		}
		respondError(w, code, err.Error())
		return
	}
	for i := range repos {
		if path, pathErr := m.repoPath(repos[i].FullName); pathErr == nil && isGitRepo(path) {
			repos[i].Cloned = true
			repos[i].Path = path
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"success": true, "repos": repos})
}

func gitEnv() map[string]string {
	return map[string]string{
		"GIT_TERMINAL_PROMPT": "0",
		"GCM_INTERACTIVE":     "never",
	}
}

func configureGit(ctx context.Context, gitExe string, account Account) error {
	env := gitEnv()
	if strings.TrimSpace(runCommand(ctx, gitExe, []string{"config", "--global", "--get", "user.name"}, "", env).stdout) == "" {
		name := strings.TrimSpace(account.Name)
		if name == "" {
			name = account.Login
		}
		if res := runCommand(ctx, gitExe, []string{"config", "--global", "user.name", name}, "", env); res.err != nil {
			return fmt.Errorf("could not set git user.name: %s", res.errorSummary())
		}
	}
	if strings.TrimSpace(runCommand(ctx, gitExe, []string{"config", "--global", "--get", "user.email"}, "", env).stdout) == "" {
		email := strings.TrimSpace(account.Email)
		if email == "" {
			email = account.NoreplyEmail()
		}
		if res := runCommand(ctx, gitExe, []string{"config", "--global", "user.email", email}, "", env); res.err != nil {
			return fmt.Errorf("could not set git user.email: %s", res.errorSummary())
		}
	}
	exe, err := os.Executable()
	if err != nil || strings.TrimSpace(exe) == "" {
		return errors.New("could not find the AntiGem bridge executable")
	}
	helper := fmt.Sprintf(`!"%s" git-credential`, filepath.ToSlash(exe))
	// Replace any previous GitHub helper entries with just our helper. The leading empty value clears helpers
	// inherited from the system/global config, as git recommends before adding an explicit helper.
	_ = runCommand(ctx, gitExe, []string{"config", "--global", "--unset-all", "credential.https://github.com.helper"}, "", env)
	if res := runCommand(ctx, gitExe, []string{"config", "--global", "--add", "credential.https://github.com.helper", ""}, "", env); res.err != nil {
		return fmt.Errorf("could not configure git credential helper: %s", res.errorSummary())
	}
	if res := runCommand(ctx, gitExe, []string{"config", "--global", "--add", "credential.https://github.com.helper", helper}, "", env); res.err != nil {
		return fmt.Errorf("could not configure git credential helper: %s", res.errorSummary())
	}
	return nil
}

var loginRe = regexp.MustCompile(`^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$`)

func ghConfigDir() string {
	if runtime.GOOS == "windows" {
		if appData := strings.TrimSpace(os.Getenv("APPDATA")); appData != "" {
			return filepath.Join(appData, "GitHub CLI")
		}
		if dir, err := os.UserConfigDir(); err == nil && dir != "" {
			return filepath.Join(dir, "GitHub CLI")
		}
	}
	if dir, err := os.UserConfigDir(); err == nil && dir != "" {
		return filepath.Join(dir, "gh")
	}
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		return filepath.Join(home, ".config", "gh")
	}
	return ""
}

func ghHostsPath() string {
	dir := ghConfigDir()
	if dir == "" {
		return ""
	}
	return filepath.Join(dir, "hosts.yml")
}

func ghHostsBlock(login string) []string {
	return []string{
		"github.com:",
		"    git_protocol: https",
		"    users:",
		"        " + login + ":",
		"    user: " + login,
	}
}

func isTopLevelLine(line string) bool {
	if line == "" || line[0] == ' ' || line[0] == '\t' || line[0] == '#' {
		return false
	}
	return strings.TrimSpace(line) != ""
}

func upsertGhHost(existing, login string) string {
	existing = strings.ReplaceAll(existing, "\r\n", "\n")
	lines := strings.Split(existing, "\n")
	for len(lines) > 0 && strings.TrimSpace(lines[len(lines)-1]) == "" {
		lines = lines[:len(lines)-1]
	}
	out := make([]string, 0, len(lines)+8)
	inserted := false
	skipBlock := false
	for _, line := range lines {
		top := isTopLevelLine(line)
		if skipBlock {
			if !top {
				continue
			}
			skipBlock = false
		}
		if top && strings.TrimSpace(line) == "github.com:" {
			out = append(out, ghHostsBlock(login)...)
			inserted = true
			skipBlock = true
			continue
		}
		out = append(out, line)
	}
	if !inserted {
		if len(out) > 0 && strings.TrimSpace(out[len(out)-1]) != "" {
			out = append(out, "")
		}
		out = append(out, ghHostsBlock(login)...)
	}
	return strings.Join(out, "\n") + "\n"
}

func stripGhHost(existing string) string {
	existing = strings.ReplaceAll(existing, "\r\n", "\n")
	lines := strings.Split(existing, "\n")
	out := make([]string, 0, len(lines))
	skipBlock := false
	for _, line := range lines {
		top := isTopLevelLine(line)
		if skipBlock {
			if !top {
				continue
			}
			skipBlock = false
		}
		if top && strings.TrimSpace(line) == "github.com:" {
			skipBlock = true
			continue
		}
		out = append(out, line)
	}
	// Drop trailing empty lines left by the removed block.
	for len(out) > 0 && strings.TrimSpace(out[len(out)-1]) == "" {
		out = out[:len(out)-1]
	}
	if len(out) == 0 {
		return ""
	}
	return strings.Join(out, "\n") + "\n"
}

func writeFileAtomic(path string, data []byte) error {
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	temp, err := os.CreateTemp(filepath.Dir(path), ".tmp-*")
	if err != nil {
		return err
	}
	tempPath := temp.Name()
	cleanup := true
	defer func() {
		if cleanup {
			_ = os.Remove(tempPath)
		}
	}()
	_ = temp.Chmod(0o600)
	if _, err := temp.Write(data); err != nil {
		temp.Close()
		return err
	}
	if err := temp.Close(); err != nil {
		return err
	}
	if err := os.Rename(tempPath, path); err != nil {
		_ = os.Remove(path)
		if err := os.Rename(tempPath, path); err != nil {
			return err
		}
	}
	cleanup = false
	return nil
}

func configureGh(login, token string) error {
	login = strings.TrimSpace(login)
	if !loginRe.MatchString(login) {
		return errors.New("GitHub returned an unexpected account name")
	}
	if err := writeGhToken(login, token); err != nil {
		return fmt.Errorf("could not store the GitHub CLI credential: %w", err)
	}
	path := ghHostsPath()
	if path == "" {
		return errors.New("GitHub CLI config folder is unavailable")
	}
	existing := ""
	if data, err := os.ReadFile(path); err == nil {
		existing = string(data)
	}
	return writeFileAtomic(path, []byte(upsertGhHost(existing, login)))
}

func removeGhHost() error {
	path := ghHostsPath()
	if path == "" {
		return nil
	}
	data, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			return nil
		}
		return err
	}
	remaining := stripGhHost(string(data))
	if remaining == "" {
		if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
			return err
		}
		return nil
	}
	return writeFileAtomic(path, []byte(remaining))
}

var fullNameRe = regexp.MustCompile(`^[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}$`)

func (m *Manager) repoPath(fullName string) (string, error) {
	if !fullNameRe.MatchString(fullName) {
		return "", errors.New("invalid repository name")
	}
	parts := strings.SplitN(fullName, "/", 2)
	owner, name := parts[0], parts[1]
	if owner == "." || owner == ".." || name == "." || name == ".." {
		return "", errors.New("invalid repository name")
	}
	base := strings.TrimSpace(m.projectsBase)
	if base == "" {
		return "", errors.New("projects folder is unavailable")
	}
	base = filepath.Clean(base)
	dest := filepath.Join(base, name)
	rel, err := filepath.Rel(base, dest)
	if err != nil || rel == "." || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) || filepath.IsAbs(rel) {
		return "", errors.New("invalid repository destination")
	}
	return dest, nil
}

func isGitRepo(path string) bool {
	if path == "" {
		return false
	}
	info, err := os.Stat(filepath.Join(path, ".git"))
	return err == nil && (info.IsDir() || info.Mode().IsRegular())
}

func decodeFullName(r *http.Request) (string, error) {
	var req struct {
		FullName string `json:"fullName"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 64<<10)).Decode(&req); err != nil {
		return "", errors.New("invalid request body")
	}
	fullName := strings.TrimSpace(req.FullName)
	if fullName == "" {
		return "", errors.New("repository name is required")
	}
	return fullName, nil
}

func (m *Manager) handleClone(w http.ResponseWriter, r *http.Request) {
	fullName, err := decodeFullName(r)
	if err != nil {
		respondError(w, "invalid_repo", err.Error())
		return
	}
	dest, err := m.repoPath(fullName)
	if err != nil {
		respondError(w, "invalid_repo", err.Error())
		return
	}
	token, err := readGitHubToken()
	if err != nil || token == "" {
		respondError(w, "no_token", "Sign in to GitHub first.")
		return
	}
	if m.isInstallingTools() {
		respondError(w, "tools", "The portable tools are still being installed. Try again in a moment.")
		return
	}
	gitExe := resolveGitExe()
	if gitExe == "" {
		respondError(w, "tools", "Git is not installed. Sign in again to install it.")
		return
	}
	m.gitMu.Lock()
	defer m.gitMu.Unlock()

	url := "https://github.com/" + fullName + ".git"
	if info, statErr := os.Stat(dest); statErr == nil {
		if info.IsDir() && isGitRepo(dest) {
			ctx, cancel := context.WithTimeout(r.Context(), 30*time.Second)
			remote := runCommand(ctx, gitExe, []string{"-C", dest, "remote", "get-url", "origin"}, "", gitEnv())
			cancel()
			actual := strings.TrimSuffix(strings.TrimSpace(remote.stdout), "/")
			if remote.err == nil && strings.EqualFold(actual, url) {
				writeJSON(w, http.StatusOK, map[string]any{
					"success":       true,
					"fullName":      fullName,
					"path":          dest,
					"alreadyCloned": true,
				})
				return
			}
			respondError(w, "repo_exists", "The folder for "+fullName+" already holds a different repository.")
			return
		}
		respondError(w, "repo_exists", "A folder named "+filepath.Base(dest)+" already exists in "+filepath.Dir(dest)+".")
		return
	} else if !os.IsNotExist(statErr) {
		respondError(w, "clone_failed", "Could not inspect the projects folder.")
		return
	}
	if err := os.MkdirAll(filepath.Dir(dest), 0o755); err != nil {
		respondError(w, "clone_failed", "Could not create the projects folder: "+err.Error())
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Minute)
	defer cancel()
	res := runCommand(ctx, gitExe, []string{"clone", "--", url, dest}, "", gitEnv())
	if res.err != nil {
		respondError(w, "clone_failed", res.errorSummary())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"success":  true,
		"fullName": fullName,
		"path":     dest,
	})
}

func (m *Manager) handleSync(w http.ResponseWriter, r *http.Request) {
	fullName, err := decodeFullName(r)
	if err != nil {
		respondError(w, "invalid_repo", err.Error())
		return
	}
	dest, err := m.repoPath(fullName)
	if err != nil {
		respondError(w, "invalid_repo", err.Error())
		return
	}
	token, err := readGitHubToken()
	if err != nil || token == "" {
		respondError(w, "no_token", "Sign in to GitHub first.")
		return
	}
	if m.isInstallingTools() {
		respondError(w, "tools", "The portable tools are still being installed. Try again in a moment.")
		return
	}
	gitExe := resolveGitExe()
	if gitExe == "" {
		respondError(w, "tools", "Git is not installed. Sign in again to install it.")
		return
	}
	m.gitMu.Lock()
	defer m.gitMu.Unlock()
	if !isGitRepo(dest) {
		respondError(w, "not_cloned", "Clone "+fullName+" first.")
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 10*time.Minute)
	defer cancel()
	if res := runCommand(ctx, gitExe, []string{"-C", dest, "fetch", "--prune", "origin"}, "", gitEnv()); res.err != nil {
		respondError(w, "sync_failed", res.errorSummary())
		return
	}
	res := runCommand(ctx, gitExe, []string{"-C", dest, "pull", "--ff-only"}, "", gitEnv())
	if res.err != nil {
		respondError(w, "sync_failed", res.errorSummary())
		return
	}
	message := firstLine(res.stdout)
	if message == "" {
		message = "Already up to date."
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"success":  true,
		"fullName": fullName,
		"path":     dest,
		"message":  message,
	})
}
