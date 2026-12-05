package main

import (
	"os"
	"strings"
	"testing"
)

func TestOfflineHTMLContent(t *testing.T) {
	page := offlineHTML("offline", 8788)
	for _, want := range []string{
		"IDUPI no está corriendo",
		"start-server.ps1",
		"Reintentar",
		"127.0.0.1:8788",
		"idupiRetry",
	} {
		if !strings.Contains(page, want) {
			t.Errorf("offline page missing %q", want)
		}
	}
	// The format string must not leak a raw verb into the CSS/JS.
	if strings.Contains(page, "%!") || strings.Contains(page, "100%%") {
		t.Errorf("format string was not applied: %q", page[:min(120, len(page))])
	}
	if !strings.Contains(page, "height: 100%") {
		t.Error("CSS height percent was not rendered")
	}
}

func TestOfflineHTMLUnauthorized(t *testing.T) {
	page := offlineHTML("unauthorized", 9100)
	if !strings.Contains(page, "El token no es válido") {
		t.Error("unauthorized page missing its title")
	}
	if !strings.Contains(page, ".idupi-token") {
		t.Error("unauthorized page should point at the token file")
	}
	if !strings.Contains(page, "127.0.0.1:9100") {
		t.Error("unauthorized page should show the attempted port")
	}
}

func TestOfflineHTMLWritesPreview(t *testing.T) {
	dir := os.Getenv("IDUPI_SPRITE_PREVIEW")
	if dir == "" {
		t.Skip("set IDUPI_SPRITE_PREVIEW to a directory to dump the offline pages")
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(dir+"/offline.html", []byte(offlineHTML("offline", 8788)), 0o644); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(dir+"/unauthorized.html", []byte(offlineHTML("unauthorized", 8788)), 0o644); err != nil {
		t.Fatal(err)
	}
}
