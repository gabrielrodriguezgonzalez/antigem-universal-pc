package github

import (
	"bufio"
	"errors"
	"fmt"
	"os"
	"strings"
)

// ErrTokenMissing is returned when no GitHub PAT is stored in the OS credential store.
var ErrTokenMissing = errors.New("GitHub token is not stored")

// The GitHub PAT lives only in Windows Credential Manager (generic credential, current user), under the same
// target the Kotlin desktop app writes ("AntiGem/bridge/<key>" with key "github-token").
const credentialTarget = "AntiGem/bridge/github-token"

func trimToken(value string) string {
	return strings.TrimSpace(value)
}

// GitCredentialMain implements `agy_ide_bridge.exe git-credential <get|store|erase>`, configured as git's
// credential helper for https://github.com. The token is read from the OS credential store on demand, so git
// can clone, pull and push private repositories without any token ever being written to git's config.
func GitCredentialMain(args []string) int {
	operation := ""
	for _, arg := range args {
		switch strings.ToLower(strings.TrimSpace(arg)) {
		case "get", "store", "erase":
			operation = strings.ToLower(strings.TrimSpace(arg))
		}
		if operation != "" {
			break
		}
	}
	values := map[string]string{}
	scanner := bufio.NewScanner(os.Stdin)
	scanner.Buffer(make([]byte, 4096), 1<<20)
	for scanner.Scan() {
		line := strings.TrimRight(scanner.Text(), "\r")
		if line == "" {
			break
		}
		if key, value, ok := strings.Cut(line, "="); ok {
			values[strings.ToLower(strings.TrimSpace(key))] = strings.TrimSpace(value)
		}
	}
	if operation == "" {
		// Very old git versions may omit the operation argument; infer it from the request.
		if _, hasPassword := values["password"]; hasPassword {
			operation = "store"
		} else {
			operation = "get"
		}
	}
	if operation != "get" {
		return 0
	}
	host := strings.ToLower(strings.TrimSpace(values["host"]))
	if h, _, _ := strings.Cut(host, ":"); h != "github.com" {
		return 0
	}
	token, err := readGitHubToken()
	if err != nil || token == "" {
		return 0
	}
	fmt.Fprintln(os.Stdout, "username=x-access-token")
	fmt.Fprintf(os.Stdout, "password=%s\n", token)
	return 0
}
