//go:build windows

package github

import (
	"errors"
	"fmt"
	"runtime"
	"strings"
	"syscall"
	"unsafe"
)

// The target name matches the Kotlin desktop app's WindowsCredentials store ("AntiGem/bridge/<key>").
// The token is never written to disk, passed on a command line or included in logs.

const (
	credTypeGeneric      = 1
	credPersistLocal     = 2
	errorNotFound        = 1168
	maxCredentialSecret  = 2560
)

var (
	advapi32        = syscall.NewLazyDLL("advapi32.dll")
	procCredReadW   = advapi32.NewProc("CredReadW")
	procCredWriteW  = advapi32.NewProc("CredWriteW")
	procCredDeleteW = advapi32.NewProc("CredDeleteW")
	procCredFree    = advapi32.NewProc("CredFree")
)

// credentialW mirrors CREDENTIALW from wincred.h on 64-bit Windows.
type credentialW struct {
	Flags              uint32
	Type               uint32
	TargetName         *uint16
	Comment            *uint16
	LastWritten        syscall.Filetime
	CredentialBlobSize uint32
	CredentialBlob     *byte
	Persist            uint32
	AttributeCount     uint32
	Attributes         uintptr
	TargetAlias        *uint16
	UserName           *uint16
}

func readGenericCredential(targetName string) (string, error) {
	if strings.TrimSpace(targetName) == "" {
		return "", errors.New("empty credential target")
	}
	target, err := syscall.UTF16PtrFromString(targetName)
	if err != nil {
		return "", err
	}
	var record *credentialW
	r1, _, callErr := procCredReadW.Call(
		uintptr(unsafe.Pointer(target)),
		uintptr(credTypeGeneric),
		0,
		uintptr(unsafe.Pointer(&record)),
	)
	if r1 == 0 {
		if errno, ok := callErr.(syscall.Errno); ok && errno == errorNotFound {
			return "", ErrTokenMissing
		}
		return "", fmt.Errorf("Windows Credential Manager read failed: %v", callErr)
	}
	defer procCredFree.Call(uintptr(unsafe.Pointer(record)))
	if record == nil || record.CredentialBlobSize == 0 || record.CredentialBlob == nil {
		return "", ErrTokenMissing
	}
	if record.CredentialBlobSize > maxCredentialSecret {
		return "", errors.New("stored credential is too long")
	}
	blob := unsafe.Slice(record.CredentialBlob, int(record.CredentialBlobSize))
	token := strings.TrimSpace(string(blob))
	if token == "" {
		return "", ErrTokenMissing
	}
	return token, nil
}

func writeGenericCredential(targetName, userName, secret string) error {
	if strings.TrimSpace(targetName) == "" {
		return errors.New("empty credential target")
	}
	if secret == "" || len(secret) > maxCredentialSecret {
		return errors.New("invalid credential length")
	}
	target, err := syscall.UTF16PtrFromString(targetName)
	if err != nil {
		return err
	}
	var user *uint16
	if userName != "" {
		user, err = syscall.UTF16PtrFromString(userName)
		if err != nil {
			return err
		}
	}
	blob := []byte(secret)
	record := credentialW{
		Type:               credTypeGeneric,
		TargetName:         target,
		CredentialBlobSize: uint32(len(blob)),
		CredentialBlob:     &blob[0],
		Persist:            credPersistLocal,
		UserName:           user,
	}
	r1, _, callErr := procCredWriteW.Call(uintptr(unsafe.Pointer(&record)), 0)
	runtime.KeepAlive(blob)
	runtime.KeepAlive(target)
	runtime.KeepAlive(user)
	runtime.KeepAlive(&record)
	if r1 == 0 {
		return fmt.Errorf("Windows Credential Manager write failed: %v", callErr)
	}
	return nil
}

func deleteGenericCredential(targetName string) error {
	if strings.TrimSpace(targetName) == "" {
		return nil
	}
	target, err := syscall.UTF16PtrFromString(targetName)
	if err != nil {
		return err
	}
	r1, _, callErr := procCredDeleteW.Call(uintptr(unsafe.Pointer(target)), uintptr(credTypeGeneric), 0)
	if r1 == 0 {
		if errno, ok := callErr.(syscall.Errno); ok && errno == errorNotFound {
			return nil
		}
		return fmt.Errorf("Windows Credential Manager delete failed: %v", callErr)
	}
	return nil
}

func readGitHubToken() (string, error) {
	return readGenericCredential(credentialTarget)
}

func writeGitHubToken(token string) error {
	return writeGenericCredential(credentialTarget, "", token)
}

func deleteGitHubToken() error {
	return deleteGenericCredential(credentialTarget)
}

func writeGhToken(username, token string) error {
	username = strings.TrimSpace(username)
	if username == "" {
		return errors.New("empty GitHub login")
	}
	return writeGenericCredential("gh:github.com:"+username, username, token)
}

func deleteGhToken(username string) error {
	username = strings.TrimSpace(username)
	if username == "" {
		return nil
	}
	return deleteGenericCredential("gh:github.com:" + username)
}
