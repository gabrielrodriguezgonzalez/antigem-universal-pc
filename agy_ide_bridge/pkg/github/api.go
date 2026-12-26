package github

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"
)

const githubAPIBase = "https://api.github.com"

type Account struct {
	Login        string `json:"login"`
	ID           int64  `json:"id"`
	Name         string `json:"name,omitempty"`
	Email        string `json:"email,omitempty"`
	AvatarURL    string `json:"avatarUrl,omitempty"`
	HTMLURL      string `json:"htmlUrl,omitempty"`
	Bio          string `json:"bio,omitempty"`
	Company      string `json:"company,omitempty"`
	Location     string `json:"location,omitempty"`
	Blog         string `json:"blog,omitempty"`
	PublicRepos  int    `json:"publicRepos"`
	PrivateRepos int    `json:"privateRepos"`
	Followers    int    `json:"followers"`
	Following    int    `json:"following"`
	Plan         string `json:"plan,omitempty"`
	CreatedAt    string `json:"createdAt,omitempty"`
}

func (a Account) NoreplyEmail() string {
	if a.Login == "" {
		return ""
	}
	if a.ID > 0 {
		return fmt.Sprintf("%d+%s@users.noreply.github.com", a.ID, a.Login)
	}
	return a.Login + "@users.noreply.github.com"
}

type Repo struct {
	FullName        string `json:"fullName"`
	Name            string `json:"name"`
	Owner           string `json:"owner"`
	Description     string `json:"description,omitempty"`
	Private         bool   `json:"private"`
	Fork            bool   `json:"fork"`
	Archived        bool   `json:"archived"`
	HTMLURL         string `json:"htmlUrl"`
	PushedAt        string `json:"pushedAt,omitempty"`
	StargazersCount int    `json:"stargazersCount"`
	Language        string `json:"language,omitempty"`
	Cloned          bool   `json:"cloned"`
	Path            string `json:"path,omitempty"`
}

type apiUser struct {
	Login             string `json:"login"`
	ID                int64  `json:"id"`
	Name              string `json:"name"`
	Email             string `json:"email"`
	AvatarURL         string `json:"avatar_url"`
	HTMLURL           string `json:"html_url"`
	Bio               string `json:"bio"`
	Company           string `json:"company"`
	Location          string `json:"location"`
	Blog              string `json:"blog"`
	PublicRepos       int    `json:"public_repos"`
	TotalPrivateRepos int    `json:"total_private_repos"`
	Followers         int    `json:"followers"`
	Following         int    `json:"following"`
	Plan              *struct {
		Name string `json:"name"`
	} `json:"plan"`
	CreatedAt string `json:"created_at"`
}

type apiRepo struct {
	FullName        string `json:"full_name"`
	Name            string `json:"name"`
	Owner           struct{ Login string `json:"login"` } `json:"owner"`
	Description     string `json:"description"`
	Private         bool   `json:"private"`
	Fork            bool   `json:"fork"`
	Archived        bool   `json:"archived"`
	HTMLURL         string `json:"html_url"`
	PushedAt        string `json:"pushed_at"`
	StargazersCount int    `json:"stargazers_count"`
	Language        string `json:"language"`
}

type apiError struct {
	status  int
	code    string
	message string
}

func (e *apiError) Error() string { return e.message }

type cachedGitHub struct {
	Account   *Account `json:"account,omitempty"`
	Scopes    string   `json:"scopes,omitempty"`
	UpdatedAt string   `json:"updatedAt,omitempty"`
}

func newAPIRequest(ctx context.Context, method, target, token string) (*http.Request, error) {
	req, err := http.NewRequestWithContext(ctx, method, target, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/vnd.github+json")
	req.Header.Set("X-GitHub-Api-Version", "2022-11-28")
	req.Header.Set("User-Agent", userAgent)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	return req, nil
}

func apiErrorMessage(resp *http.Response) string {
	body, err := io.ReadAll(io.LimitReader(resp.Body, 4000))
	if err != nil {
		return fmt.Sprintf("GitHub API returned HTTP %d", resp.StatusCode)
	}
	var payload struct {
		Message string `json:"message"`
	}
	if json.Unmarshal(body, &payload) == nil && strings.TrimSpace(payload.Message) != "" {
		return truncateText(payload.Message, 240)
	}
	return fmt.Sprintf("GitHub API returned HTTP %d", resp.StatusCode)
}

func fetchAccount(ctx context.Context, token string) (Account, string, error) {
	client := &http.Client{Timeout: 45 * time.Second}
	req, err := newAPIRequest(ctx, http.MethodGet, githubAPIBase+"/user", token)
	if err != nil {
		return Account{}, "", err
	}
	resp, err := client.Do(req)
	if err != nil {
		return Account{}, "", errors.New("Could not reach GitHub. Check the Internet connection.")
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusUnauthorized {
		return Account{}, "", &apiError{status: resp.StatusCode, code: "invalid_token", message: "GitHub rejected the token. It may be expired or revoked."}
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return Account{}, "", &apiError{status: resp.StatusCode, code: "github_api_error", message: apiErrorMessage(resp)}
	}
	var user apiUser
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&user); err != nil {
		return Account{}, "", errors.New("GitHub returned an unexpected account response")
	}
	if strings.TrimSpace(user.Login) == "" {
		return Account{}, "", errors.New("GitHub did not return an account login")
	}
	account := Account{
		Login:        user.Login,
		ID:           user.ID,
		Name:         strings.TrimSpace(user.Name),
		Email:        strings.TrimSpace(user.Email),
		AvatarURL:    user.AvatarURL,
		HTMLURL:      user.HTMLURL,
		Bio:          strings.TrimSpace(user.Bio),
		Company:      strings.TrimSpace(user.Company),
		Location:     strings.TrimSpace(user.Location),
		Blog:         strings.TrimSpace(user.Blog),
		PublicRepos:  user.PublicRepos,
		PrivateRepos: user.TotalPrivateRepos,
		Followers:    user.Followers,
		Following:    user.Following,
		CreatedAt:    user.CreatedAt,
	}
	if user.Plan != nil {
		account.Plan = strings.TrimSpace(user.Plan.Name)
	}
	scopes := strings.TrimSpace(resp.Header.Get("X-OAuth-Scopes"))
	return account, scopes, nil
}

func fetchRepos(ctx context.Context, token string) ([]Repo, error) {
	client := &http.Client{Timeout: 90 * time.Second}
	next := githubAPIBase + "/user/repos?per_page=100&sort=pushed&affiliation=owner,collaborator,organization_member"
	repos := make([]Repo, 0, 64)
	for page := 0; next != "" && page < 20; page++ {
		req, err := newAPIRequest(ctx, http.MethodGet, next, token)
		if err != nil {
			return nil, err
		}
		resp, err := client.Do(req)
		if err != nil {
			return nil, errors.New("Could not reach GitHub. Check the Internet connection.")
		}
		if resp.StatusCode == http.StatusUnauthorized {
			resp.Body.Close()
			return nil, &apiError{status: resp.StatusCode, code: "invalid_token", message: "GitHub rejected the token. It may be expired or revoked."}
		}
		if resp.StatusCode < 200 || resp.StatusCode >= 300 {
			message := apiErrorMessage(resp)
			resp.Body.Close()
			return nil, &apiError{status: resp.StatusCode, code: "github_api_error", message: message}
		}
		var batch []apiRepo
		decodeErr := json.NewDecoder(io.LimitReader(resp.Body, 8<<20)).Decode(&batch)
		link := resp.Header.Get("Link")
		resp.Body.Close()
		if decodeErr != nil {
			return nil, errors.New("GitHub returned an unexpected repository list")
		}
		for _, raw := range batch {
			repos = append(repos, Repo{
				FullName:        raw.FullName,
				Name:            raw.Name,
				Owner:           raw.Owner.Login,
				Description:     raw.Description,
				Private:         raw.Private,
				Fork:            raw.Fork,
				Archived:        raw.Archived,
				HTMLURL:         raw.HTMLURL,
				PushedAt:        raw.PushedAt,
				StargazersCount: raw.StargazersCount,
				Language:        raw.Language,
			})
		}
		next = nextLink(link)
	}
	return repos, nil
}

func nextLink(link string) string {
	for _, part := range strings.Split(link, ",") {
		if !strings.Contains(part, `rel="next"`) {
			continue
		}
		urlPart := strings.TrimSpace(strings.SplitN(part, ";", 2)[0])
		if strings.HasPrefix(urlPart, "<") && strings.HasSuffix(urlPart, ">") {
			candidate := urlPart[1 : len(urlPart)-1]
			if parsed, err := url.Parse(candidate); err == nil && parsed.Scheme == "https" && parsed.Host == "api.github.com" {
				return candidate
			}
		}
	}
	return ""
}

func cacheFilePath() string {
	dir := configDir()
	if dir == "" {
		return ""
	}
	return filepath.Join(dir, "github.json")
}

func loadCachedGitHub() cachedGitHub {
	path := cacheFilePath()
	if path == "" {
		return cachedGitHub{}
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return cachedGitHub{}
	}
	var cached cachedGitHub
	if json.Unmarshal(data, &cached) != nil {
		return cachedGitHub{}
	}
	if cached.Account != nil && strings.TrimSpace(cached.Account.Login) == "" {
		cached.Account = nil
	}
	return cached
}

func saveCachedGitHub(cached cachedGitHub) error {
	path := cacheFilePath()
	if path == "" {
		return errors.New("AntiGem config folder is unavailable")
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
		return err
	}
	data, err := json.MarshalIndent(cached, "", "  ")
	if err != nil {
		return err
	}
	temp, err := os.CreateTemp(filepath.Dir(path), ".github-*.tmp")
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

func deleteCachedGitHub() {
	if path := cacheFilePath(); path != "" {
		_ = os.Remove(path)
	}
}
