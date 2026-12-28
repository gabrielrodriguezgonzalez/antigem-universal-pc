package github

import (
	"archive/zip"
	"bytes"
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path"
	"path/filepath"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"time"

	"gemini-server/pkg/config"
	"gemini-server/pkg/procgroup"
)

const (
	minGitVersion = "2.56.1.2"
	ghVersion     = "2.108.0"
	minGitURL     = "https://github.com/git-for-windows/git/releases/download/v2.56.1.windows.2/MinGit-2.56.1.2-64-bit.zip"
	ghURL         = "https://github.com/cli/cli/releases/download/v2.108.0/gh_2.108.0_windows_amd64.zip"
	maxGitZipSize = int64(120 << 20)
	maxGhZipSize  = int64(80 << 20)
	maxZipEntry   = int64(512 << 20)
	maxZipTotal   = int64(1 << 30)
	userAgent     = "AntiGem-Universal-PC"

	downloadAttempts = 8
	downloadIdle     = 60 * time.Second
)

// Progress describes what the portable-tool installer is doing so the desktop app can show it live.
type Progress struct {
	Stage      string `json:"stage,omitempty"` // checking, downloading, extracting, configuring
	Tool       string `json:"tool,omitempty"`  // git, gh
	Downloaded int64  `json:"downloaded,omitempty"`
	Total      int64  `json:"total,omitempty"`
	Percent    int    `json:"percent,omitempty"`
	Attempt    int    `json:"attempt,omitempty"`
}

// ProgressFunc receives installation progress updates. It must be safe to call from the download goroutine.
type ProgressFunc func(Progress)

func reportProgress(progress ProgressFunc, p Progress) {
	if progress != nil {
		progress(p)
	}
}

func toolsDir() string {
	root := config.AntiGemDataRoot()
	if root == "" {
		return ""
	}
	return filepath.Join(root, "tools")
}

func configDir() string {
	root := config.AntiGemDataRoot()
	if root == "" {
		return ""
	}
	return filepath.Join(root, "config")
}

func fileExists(p string) bool {
	if p == "" {
		return false
	}
	info, err := os.Stat(p)
	return err == nil && !info.IsDir()
}

func portableGitExe() string {
	if runtime.GOOS != "windows" {
		return ""
	}
	root := filepath.Join(toolsDir(), "git")
	for _, candidate := range []string{
		filepath.Join(root, "cmd", "git.exe"),
		filepath.Join(root, "bin", "git.exe"),
		filepath.Join(root, "git.exe"),
		filepath.Join(root, "mingw64", "bin", "git.exe"),
	} {
		if fileExists(candidate) {
			return candidate
		}
	}
	return ""
}

func portableGhExe() string {
	if runtime.GOOS != "windows" {
		return ""
	}
	root := filepath.Join(toolsDir(), "gh")
	for _, candidate := range []string{
		filepath.Join(root, "bin", "gh.exe"),
		filepath.Join(root, "gh.exe"),
	} {
		if fileExists(candidate) {
			return candidate
		}
	}
	return ""
}

func resolveGitExe() string {
	if p := portableGitExe(); p != "" {
		return p
	}
	return config.SafeLookPath("git")
}

func resolveGhExe() string {
	if p := portableGhExe(); p != "" {
		return p
	}
	return config.SafeLookPath("gh")
}

// ensureTools installs MinGit and the GitHub CLI into %LOCALAPPDATA%\AntiGem\tools on Windows.
func ensureTools(ctx context.Context, progress ProgressFunc) (string, string, error) {
	if runtime.GOOS != "windows" {
		gitExe := resolveGitExe()
		if gitExe == "" {
			return "", "", errors.New("git is not installed")
		}
		ghExe := resolveGhExe()
		if ghExe == "" {
			return "", "", errors.New("GitHub CLI (gh) is not installed")
		}
		return gitExe, ghExe, nil
	}
	adoptLegacyPartialDownloads(portableGitExe() == "", portableGhExe() == "")
	gitExe := portableGitExe()
	if gitExe == "" {
		if err := installZipTool(ctx, minGitURL, filepath.Join(toolsDir(), "git"), maxGitZipSize, "git", progress); err != nil {
			return "", "", fmt.Errorf("could not install Git for Windows: %w", err)
		}
		gitExe = portableGitExe()
		if gitExe == "" {
			return "", "", errors.New("Git was extracted but cmd/git.exe was not found")
		}
	}
	ghExe := portableGhExe()
	if ghExe == "" {
		if err := installZipTool(ctx, ghURL, filepath.Join(toolsDir(), "gh"), maxGhZipSize, "gh", progress); err != nil {
			return "", "", fmt.Errorf("could not install GitHub CLI: %w", err)
		}
		ghExe = portableGhExe()
		if ghExe == "" {
			return "", "", errors.New("GitHub CLI was extracted but bin/gh.exe was not found")
		}
	}
	return gitExe, ghExe, nil
}

// adoptLegacyPartialDownloads rescues a download left by AntiGem 1.0.3 (which used temporary download-*.zip
// files) so the upgrade does not start the download from zero. The old version downloaded git first, then gh.
func adoptLegacyPartialDownloads(needGit, needGh bool) {
	tools := toolsDir()
	if tools == "" {
		return
	}
	matches, err := filepath.Glob(filepath.Join(tools, "download-*.zip"))
	if err != nil || len(matches) == 0 {
		return
	}
	sort.Slice(matches, func(i, j int) bool {
		fi, ei := os.Stat(matches[i])
		fj, ej := os.Stat(matches[j])
		if ei != nil || ej != nil {
			return false
		}
		return fi.Size() > fj.Size()
	})
	target := ""
	if needGit {
		target = filepath.Join(tools, ".git.zip.part")
	} else if needGh {
		target = filepath.Join(tools, ".gh.zip.part")
	}
	moved := ""
	if target != "" {
		if _, statErr := os.Stat(target); os.IsNotExist(statErr) {
			if renameErr := os.Rename(matches[0], target); renameErr == nil {
				moved = matches[0]
			}
		}
	}
	for _, p := range matches {
		if p != moved {
			_ = os.Remove(p)
		}
	}
}

func validZipFile(path string) bool {
	info, err := os.Stat(path)
	if err != nil || info.Size() == 0 {
		return false
	}
	reader, err := zip.OpenReader(path)
	if err != nil {
		return false
	}
	_ = reader.Close()
	return true
}

// DownloadResumable downloads a single file (a jar or script) into dest, keeping a fixed .part file so an
// interrupted transfer resumes across retries and app updates. validate, when provided, checks the file before
// it replaces dest.
func DownloadResumable(ctx context.Context, url, dest string, maxSize int64, kind string, progress ProgressFunc, validate func(string) error) error {
	if err := os.MkdirAll(filepath.Dir(dest), 0o755); err != nil {
		return err
	}
	if info, err := os.Stat(dest); err == nil && info.Size() > 0 && (validate == nil || validate(dest) == nil) {
		return nil
	}
	part := dest + ".part"
	file, err := os.OpenFile(part, os.O_CREATE|os.O_RDWR, 0o600)
	if err != nil {
		return err
	}
	if err := downloadArchive(ctx, url, file, maxSize, kind, progress); err != nil {
		_ = file.Close()
		return err
	}
	if err := file.Sync(); err != nil {
		_ = file.Close()
		return err
	}
	if err := file.Close(); err != nil {
		return err
	}
	if validate != nil {
		if err := validate(part); err != nil {
			_ = os.Remove(part)
			return fmt.Errorf("invalid %s download: %w", kind, err)
		}
	}
	if err := os.Remove(dest); err != nil && !os.IsNotExist(err) {
		return err
	}
	return os.Rename(part, dest)
}

// InstallZipTool downloads (resumably) and extracts a portable ZIP tool into the AntiGem tools folder.
// It is shared with the Node.js runtime installer.
func InstallZipTool(ctx context.Context, url, dest string, maxSize int64, kind string, progress ProgressFunc) error {
	return installZipTool(ctx, url, dest, maxSize, kind, progress)
}

func installZipTool(ctx context.Context, url, dest string, maxSize int64, kind string, progress ProgressFunc) error {
	tools := toolsDir()
	if tools == "" {
		return errors.New("AntiGem data folder is unavailable")
	}
	if err := os.MkdirAll(tools, 0o755); err != nil {
		return err
	}
	// A fixed partial file lets a retry (even after closing and reopening AntiGem) continue where it stopped.
	partPath := filepath.Join(tools, "."+kind+".zip.part")
	if !validZipFile(partPath) {
		zipFile, err := os.OpenFile(partPath, os.O_CREATE|os.O_RDWR, 0o600)
		if err != nil {
			return err
		}
		if err := downloadArchive(ctx, url, zipFile, maxSize, kind, progress); err != nil {
			_ = zipFile.Close()
			return err
		}
		if err := zipFile.Sync(); err != nil {
			_ = zipFile.Close()
			return err
		}
		if err := zipFile.Close(); err != nil {
			return err
		}
	}
	tmpDir, err := os.MkdirTemp(tools, "extract-*")
	if err != nil {
		_ = os.Remove(partPath)
		return err
	}
	defer os.RemoveAll(tmpDir)
	if err := unzipArchive(partPath, tmpDir, kind, progress); err != nil {
		_ = os.Remove(partPath)
		return err
	}
	root, err := locateExtractedRoot(tmpDir, kind)
	if err != nil {
		_ = os.Remove(partPath)
		return err
	}
	if err := os.RemoveAll(dest); err != nil {
		_ = os.Remove(partPath)
		return err
	}
	if err := os.Rename(root, dest); err != nil {
		_ = os.Remove(partPath)
		return err
	}
	if root != tmpDir {
		_ = os.RemoveAll(tmpDir)
	}
	_ = os.Remove(partPath)
	return nil
}

var archiveClient = &http.Client{
	Transport: &http.Transport{
		Proxy: http.ProxyFromEnvironment,
		DialContext: (&net.Dialer{
			Timeout:   20 * time.Second,
			KeepAlive: 30 * time.Second,
		}).DialContext,
		TLSHandshakeTimeout:   20 * time.Second,
		ResponseHeaderTimeout: 45 * time.Second,
		IdleConnTimeout:       90 * time.Second,
		// GitHub release downloads can stall on HTTP/2 through some proxies and unstable links; HTTP/1.1 is
		// reliable and supports Range resumes.
		ForceAttemptHTTP2: false,
		TLSNextProto:      map[string]func(string, *tls.Conn) http.RoundTripper{},
	},
}

func retryDelay(attempt int) time.Duration {
	delay := time.Duration(attempt) * 2 * time.Second
	if delay > 10*time.Second {
		delay = 10 * time.Second
	}
	return delay
}

func sleepContext(ctx context.Context, delay time.Duration) bool {
	timer := time.NewTimer(delay)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-timer.C:
		return true
	}
}

func parseContentRangeTotal(value string) int64 {
	value = strings.TrimSpace(value)
	if value == "" {
		return 0
	}
	idx := strings.LastIndex(value, "/")
	if idx < 0 {
		return 0
	}
	total := strings.TrimSpace(value[idx+1:])
	if total == "*" || total == "" {
		return 0
	}
	n, err := strconv.ParseInt(total, 10, 64)
	if err != nil || n < 0 {
		return 0
	}
	return n
}

func downloadArchive(ctx context.Context, url string, file *os.File, maxSize int64, tool string, progress ProgressFunc) error {
	var lastErr error
	for attempt := 1; attempt <= downloadAttempts; attempt++ {
		if err := ctx.Err(); err != nil {
			return err
		}
		info, err := file.Stat()
		if err != nil {
			return err
		}
		offset := info.Size()
		if offset > maxSize {
			if err := file.Truncate(0); err != nil {
				return err
			}
			offset = 0
		}
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
		if err != nil {
			return err
		}
		req.Header.Set("User-Agent", userAgent)
		req.Header.Set("Accept-Encoding", "identity")
		if offset > 0 {
			req.Header.Set("Range", fmt.Sprintf("bytes=%d-", offset))
		}
		reportProgress(progress, Progress{
			Stage: "downloading", Tool: tool, Downloaded: offset, Attempt: attempt,
		})

		attemptCtx, cancelAttempt := context.WithCancel(ctx)
		idle := time.AfterFunc(downloadIdle, cancelAttempt)
		resp, err := archiveClient.Do(req.WithContext(attemptCtx))
		if err != nil {
			idle.Stop()
			cancelAttempt()
			if ctx.Err() != nil {
				return ctx.Err()
			}
			lastErr = err
			if !sleepContext(ctx, retryDelay(attempt)) {
				return ctx.Err()
			}
			continue
		}

		status := resp.StatusCode
		if status == http.StatusRequestedRangeNotSatisfiable && offset > 0 {
			resp.Body.Close()
			idle.Stop()
			cancelAttempt()
			_ = file.Truncate(0)
			offset = 0
			lastErr = errors.New("download range was rejected")
			continue
		}
		if status == http.StatusOK {
			if offset != 0 {
				if err := file.Truncate(0); err != nil {
					resp.Body.Close()
					idle.Stop()
					cancelAttempt()
					return err
				}
				offset = 0
			}
		} else if status != http.StatusPartialContent {
			resp.Body.Close()
			idle.Stop()
			cancelAttempt()
			lastErr = fmt.Errorf("download returned HTTP %d", status)
			if status < 500 && status != http.StatusTooManyRequests {
				return lastErr
			}
			if !sleepContext(ctx, retryDelay(attempt)) {
				return ctx.Err()
			}
			continue
		}

		total := int64(0)
		if status == http.StatusPartialContent {
			total = parseContentRangeTotal(resp.Header.Get("Content-Range"))
			if total == 0 && resp.ContentLength > 0 {
				total = offset + resp.ContentLength
			}
		} else if resp.ContentLength > 0 {
			total = resp.ContentLength
		}
		if total > maxSize {
			resp.Body.Close()
			idle.Stop()
			cancelAttempt()
			return errors.New("download is larger than expected")
		}
		if _, err := file.Seek(offset, io.SeekStart); err != nil {
			resp.Body.Close()
			idle.Stop()
			cancelAttempt()
			return err
		}

		buf := make([]byte, 64<<10)
		written := offset
		var copyErr error
		lastReport := time.Now()
		for {
			n, readErr := resp.Body.Read(buf)
			if n > 0 {
				if written+int64(n) > maxSize {
					copyErr = errors.New("download is larger than expected")
					break
				}
				if _, writeErr := file.Write(buf[:n]); writeErr != nil {
					copyErr = writeErr
					break
				}
				written += int64(n)
				idle.Reset(downloadIdle)
				if time.Since(lastReport) >= 120*time.Millisecond {
					percent := 0
					if total > 0 {
						percent = int(written * 100 / total)
						if percent > 100 {
							percent = 100
						}
					}
					reportProgress(progress, Progress{
						Stage: "downloading", Tool: tool, Downloaded: written, Total: total,
						Percent: percent, Attempt: attempt,
					})
					lastReport = time.Now()
				}
			}
			if readErr == io.EOF {
				break
			}
			if readErr != nil {
				copyErr = readErr
				break
			}
		}
		idle.Stop()
		cancelAttempt()
		resp.Body.Close()
		if copyErr == nil {
			if total > 0 && written != total {
				copyErr = errors.New("download ended early")
			} else if err := file.Sync(); err != nil {
				copyErr = err
			}
		}
		if copyErr == nil {
			percent := 100
			if total > 0 {
				percent = int(written * 100 / total)
				if percent > 100 {
					percent = 100
				}
			}
			reportProgress(progress, Progress{
				Stage: "downloading", Tool: tool, Downloaded: written, Total: total,
				Percent: percent, Attempt: attempt,
			})
			return nil
		}
		lastErr = copyErr
		if ctx.Err() != nil {
			return ctx.Err()
		}
		if !sleepContext(ctx, retryDelay(attempt)) {
			return ctx.Err()
		}
	}
	if lastErr == nil {
		lastErr = errors.New("download failed")
	}
	return fmt.Errorf("%w (after %d attempts)", lastErr, downloadAttempts)
}

func unzipArchive(zipPath, dest, kind string, progress ProgressFunc) error {
	reader, err := zip.OpenReader(zipPath)
	if err != nil {
		return err
	}
	defer reader.Close()
	totalFiles := len(reader.File)
	var total int64
	lastReport := time.Now()
	for index, entry := range reader.File {
		name := strings.ReplaceAll(entry.Name, "\\", "/")
		clean := path.Clean(name)
		if clean == "." || clean == "" {
			continue
		}
		if clean == ".." || strings.HasPrefix(clean, "../") || strings.HasPrefix(clean, "/") || strings.Contains(clean, ":") {
			return fmt.Errorf("unsafe archive path")
		}
		target := filepath.Join(dest, filepath.FromSlash(clean))
		rel, err := filepath.Rel(dest, target)
		if err != nil || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) || filepath.IsAbs(rel) {
			return fmt.Errorf("unsafe archive path")
		}
		if entry.FileInfo().IsDir() {
			if err := os.MkdirAll(target, 0o755); err != nil {
				return err
			}
			continue
		}
		if entry.Mode()&os.ModeSymlink != 0 {
			return errors.New("archive contains an unsupported symlink")
		}
		if entry.UncompressedSize64 > uint64(maxZipEntry) {
			return errors.New("archive entry is too large")
		}
		total += int64(entry.UncompressedSize64)
		if total > maxZipTotal {
			return errors.New("archive is too large")
		}
		if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
			return err
		}
		src, err := entry.Open()
		if err != nil {
			return err
		}
		out, err := os.OpenFile(target, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o644)
		if err != nil {
			src.Close()
			return err
		}
		_, copyErr := io.Copy(out, io.LimitReader(src, maxZipEntry+1))
		closeErr := out.Close()
		src.Close()
		if copyErr != nil {
			return copyErr
		}
		if closeErr != nil {
			return closeErr
		}
		if time.Since(lastReport) >= 150*time.Millisecond || index+1 == totalFiles {
			percent := 0
			if totalFiles > 0 {
				percent = (index + 1) * 100 / totalFiles
			}
			reportProgress(progress, Progress{Stage: "extracting", Tool: kind, Percent: percent})
			lastReport = time.Now()
		}
	}
	return nil
}

func locateExtractedRoot(tmpDir, kind string) (string, error) {
	target := "git.exe"
	isNode := kind == "node" || strings.HasPrefix(kind, "node-")
	switch {
	case kind == "gh":
		target = "gh.exe"
	case isNode:
		target = "node.exe"
	case kind == "rea-java":
		target = "java.exe"
	case kind == "rea-adb":
		target = "adb.exe"
	case kind == "rea-rizin":
		target = "rizin.exe"
	}
	var preferred []string
	var others []string
	err := filepath.Walk(tmpDir, func(p string, info os.FileInfo, walkErr error) error {
		if walkErr != nil || info == nil || info.IsDir() {
			return nil
		}
		if !strings.EqualFold(info.Name(), target) {
			return nil
		}
		parent := strings.ToLower(filepath.Base(filepath.Dir(p)))
		if (kind == "git" && parent == "cmd") || (kind == "gh" && parent == "bin") || isNode || kind == "rea-rizin" {
			preferred = append(preferred, p)
		} else {
			others = append(others, p)
		}
		return nil
	})
	if err != nil {
		return "", err
	}
	candidates := preferred
	if len(candidates) == 0 {
		candidates = others
	}
	if len(candidates) == 0 {
		return "", fmt.Errorf("%s was not found inside the archive", target)
	}
	exe := candidates[0]
	parent := filepath.Dir(exe)
	base := strings.ToLower(filepath.Base(parent))
	if base == "cmd" || base == "bin" {
		return filepath.Dir(parent), nil
	}
	return parent, nil
}

func commandEnv() []string {
	env := os.Environ()
	dirs := config.ToolBinDirs()
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		if runtime.GOOS == "windows" {
			dirs = append(dirs, filepath.Join(home, ".local", "bin"), filepath.Join(home, ".gemini", "bin"))
		}
	}
	if len(dirs) > 0 {
		env = config.PrependPath(env, dirs...)
	}
	return env
}

func withEnv(env []string, extra map[string]string) []string {
	out := append([]string(nil), env...)
	for key, value := range extra {
		found := false
		for i, entry := range out {
			k, _, ok := strings.Cut(entry, "=")
			if !ok {
				continue
			}
			if k == key || (runtime.GOOS == "windows" && strings.EqualFold(k, key)) {
				out[i] = key + "=" + value
				found = true
				break
			}
		}
		if !found {
			out = append(out, key+"="+value)
		}
	}
	return out
}

type commandResult struct {
	stdout   string
	stderr   string
	exitCode int
	err      error
}

func runCommand(ctx context.Context, bin string, args []string, stdin string, extraEnv map[string]string) commandResult {
	cmd := exec.CommandContext(ctx, bin, args...)
	cmd.Env = withEnv(commandEnv(), extraEnv)
	if stdin != "" {
		cmd.Stdin = strings.NewReader(stdin)
	}
	var stdout, stderr bytes.Buffer
	cmd.Stdout = &stdout
	cmd.Stderr = &stderr
	procgroup.HideConsole(cmd)
	err := cmd.Run()
	code := 0
	if err != nil {
		code = -1
		if exitErr, ok := err.(*exec.ExitError); ok {
			code = exitErr.ExitCode()
		}
	}
	return commandResult{
		stdout:   strings.TrimSpace(stdout.String()),
		stderr:   strings.TrimSpace(stderr.String()),
		exitCode: code,
		err:      err,
	}
}

func (r commandResult) errorSummary() string {
	if text := strings.TrimSpace(r.stderr); text != "" {
		return truncateText(text, 400)
	}
	if text := strings.TrimSpace(r.stdout); text != "" {
		return truncateText(text, 400)
	}
	if r.err != nil {
		return truncateText(r.err.Error(), 400)
	}
	return fmt.Sprintf("exit code %d", r.exitCode)
}

func firstLine(text string) string {
	for _, line := range strings.Split(text, "\n") {
		if trimmed := strings.TrimSpace(line); trimmed != "" {
			return truncateText(trimmed, 160)
		}
	}
	return ""
}

func truncateText(text string, limit int) string {
	text = strings.TrimSpace(text)
	if limit <= 0 || len(text) <= limit {
		return text
	}
	return strings.TrimSpace(text[:limit]) + "…"
}

func toolVersion(parent context.Context, bin string, args ...string) string {
	if bin == "" {
		return ""
	}
	ctx, cancel := context.WithTimeout(parent, 6*time.Second)
	defer cancel()
	res := runCommand(ctx, bin, args, "", nil)
	if res.err != nil {
		return ""
	}
	return firstLine(res.stdout)
}
