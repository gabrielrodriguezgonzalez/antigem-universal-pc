//go:build !windows

package github

import (
	"errors"
	"os"
	"path/filepath"
)

// Non-Windows development fallback (the PC build stores the token in Windows Credential Manager).
func fallbackTokenPath() (string, error) {
	home, err := os.UserHomeDir()
	if err != nil || home == "" {
		return "", errors.New("home directory unavailable")
	}
	return filepath.Join(home, ".antigem", "github_token"), nil
}

func readGenericCredential(string) (string, error) {
	return readGitHubToken()
}

func writeGenericCredential(targetName, _, secret string) error {
	if targetName != credentialTarget {
		// gh keyring entries on macOS/Linux are managed by gh itself; nothing to mirror here.
		return nil
	}
	return writeGitHubToken(secret)
}

func deleteGenericCredential(targetName string) error {
	if targetName != credentialTarget {
		return nil
	}
	return deleteGitHubToken()
}

func readGitHubToken() (string, error) {
	path, err := fallbackTokenPath()
	if err != nil {
		return "", ErrTokenMissing
	}
	data, err := os.ReadFile(path)
	if err != nil {
		if os.IsNotExist(err) {
			return "", ErrTokenMissing
		}
		return "", err
	}
	token := trimToken(string(data))
	if token == "" {
		return "", ErrTokenMissing
	}
	return token, nil
}

func writeGitHubToken(token string) error {
	path, err := fallbackTokenPath()
	if err != nil {
		return err
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	return os.WriteFile(path, []byte(token), 0o600)
}

func deleteGitHubToken() error {
	path, err := fallbackTokenPath()
	if err != nil {
		return err
	}
	if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
		return err
	}
	return nil
}

func writeGhToken(_, _ string) error { return nil }

func deleteGhToken(string) error { return nil }
