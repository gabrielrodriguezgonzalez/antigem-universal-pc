package github

import (
	"archive/zip"
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path"
	"path/filepath"
	"runtime"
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
)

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
func ensureTools(ctx context.Context) (string, string, error) {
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
	gitExe := portableGitExe()
	if gitExe == "" {
		if err := installZipTool(ctx, minGitURL, filepath.Join(toolsDir(), "git"), maxGitZipSize, "git"); err != nil {
			return "", "", fmt.Errorf("could not install Git for Windows: %w", err)
		}
		gitExe = portableGitExe()
		if gitExe == "" {
			return "", "", errors.New("Git was extracted but cmd/git.exe was not found")
		}
	}
	ghExe := portableGhExe()
	if ghExe == "" {
		if err := installZipTool(ctx, ghURL, filepath.Join(toolsDir(), "gh"), maxGhZipSize, "gh"); err != nil {
			return "", "", fmt.Errorf("could not install GitHub CLI: %w", err)
		}
		ghExe = portableGhExe()
		if ghExe == "" {
			return "", "", errors.New("GitHub CLI was extracted but bin/gh.exe was not found")
		}
	}
	return gitExe, ghExe, nil
}

func installZipTool(ctx context.Context, url, dest string, maxSize int64, kind string) error {
	tools := toolsDir()
	if tools == "" {
		return errors.New("AntiGem data folder is unavailable")
	}
	if err := os.MkdirAll(tools, 0o755); err != nil {
		return err
	}
	zipFile, err := os.CreateTemp(tools, "download-*.zip")
	if err != nil {
		return err
	}
	zipPath := zipFile.Name()
	defer os.Remove(zipPath)
	if err := downloadArchive(ctx, url, zipFile, maxSize); err != nil {
		zipFile.Close()
		return err
	}
	if err := zipFile.Close(); err != nil {
		return err
	}
	tmpDir, err := os.MkdirTemp(tools, "extract-*")
	if err != nil {
		return err
	}
	defer os.RemoveAll(tmpDir)
	if err := unzipArchive(zipPath, tmpDir); err != nil {
		return err
	}
	root, err := locateExtractedRoot(tmpDir, kind)
	if err != nil {
		return err
	}
	if err := os.RemoveAll(dest); err != nil {
		return err
	}
	if err := os.Rename(root, dest); err != nil {
		return err
	}
	if root != tmpDir {
		_ = os.RemoveAll(tmpDir)
	}
	return nil
}

func downloadArchive(ctx context.Context, url string, file *os.File, maxSize int64) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", userAgent)
	client := &http.Client{Timeout: 20 * time.Minute}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("download returned HTTP %d", resp.StatusCode)
	}
	written, err := io.Copy(file, io.LimitReader(resp.Body, maxSize+1))
	if err != nil {
		return err
	}
	if written > maxSize {
		return errors.New("download is larger than expected")
	}
	return nil
}

func unzipArchive(zipPath, dest string) error {
	reader, err := zip.OpenReader(zipPath)
	if err != nil {
		return err
	}
	defer reader.Close()
	var total int64
	for _, entry := range reader.File {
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
	}
	return nil
}

func locateExtractedRoot(tmpDir, kind string) (string, error) {
	target := "git.exe"
	if kind == "gh" {
		target = "gh.exe"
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
		if (kind == "git" && parent == "cmd") || (kind == "gh" && parent == "bin") {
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
