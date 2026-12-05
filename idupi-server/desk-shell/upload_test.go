package main

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
)

func TestUploadFilesSendsMultipartWithToken(t *testing.T) {
	var gotAuth string
	var gotFilename string
	var gotBody string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != deskAttachmentsPath {
			t.Errorf("path = %q", r.URL.Path)
		}
		gotAuth = r.Header.Get("Authorization")
		if r.ContentLength <= 0 || len(r.TransferEncoding) != 0 {
			t.Errorf("expected a fixed Content-Length, got %d / %v", r.ContentLength, r.TransferEncoding)
		}
		if err := r.ParseMultipartForm(1 << 20); err != nil {
			t.Errorf("ParseMultipartForm: %v", err)
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		file, header, err := r.FormFile("file")
		if err != nil {
			t.Errorf("FormFile(file): %v", err)
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		defer file.Close()
		gotFilename = header.Filename
		data, _ := io.ReadAll(file)
		gotBody = string(data)
		w.WriteHeader(http.StatusCreated)
		_, _ = w.Write([]byte(`{"id":"abc"}`))
	}))
	defer srv.Close()

	dir := t.TempDir()
	path := filepath.Join(dir, "note.txt")
	if err := os.WriteFile(path, []byte("hola"), 0o644); err != nil {
		t.Fatal(err)
	}
	client := newAttachmentClient(srv.URL, func() string { return "tok" })
	res := client.uploadFiles(context.Background(), []string{path})
	if res.Uploaded != 1 || res.Failed != 0 || res.Skipped != 0 {
		t.Fatalf("result = %+v", res)
	}
	if gotAuth != "Bearer tok" {
		t.Errorf("Authorization = %q", gotAuth)
	}
	if gotFilename != "note.txt" || gotBody != "hola" {
		t.Errorf("filename/body = %q/%q", gotFilename, gotBody)
	}
}

func TestUploadFilesSkipsDirectoriesAndOversized(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		t.Errorf("unexpected request for %s", r.URL.Path)
	}))
	defer srv.Close()
	dir := t.TempDir()
	big := filepath.Join(dir, "big.bin")
	if err := os.WriteFile(big, make([]byte, 64), 0o644); err != nil {
		t.Fatal(err)
	}
	client := newAttachmentClient(srv.URL, func() string { return "" })
	client.maxSize = 10
	res := client.uploadFiles(context.Background(), []string{big, dir, filepath.Join(dir, "missing.bin")})
	if res.Skipped != 3 || res.Uploaded != 0 || res.Failed != 0 {
		t.Fatalf("result = %+v, want 3 skipped", res)
	}
}

func TestUploadReportsHTTPFailure(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusInternalServerError)
	}))
	defer srv.Close()
	dir := t.TempDir()
	path := filepath.Join(dir, "a.txt")
	if err := os.WriteFile(path, []byte("x"), 0o644); err != nil {
		t.Fatal(err)
	}
	client := newAttachmentClient(srv.URL, func() string { return "" })
	res := client.uploadFiles(context.Background(), []string{path})
	if res.Failed != 1 || res.Uploaded != 0 {
		t.Fatalf("result = %+v", res)
	}
}
