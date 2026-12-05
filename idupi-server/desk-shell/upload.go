package main

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"mime/multipart"
	"net/http"
	"os"
	"path/filepath"
	"time"
)

// attachmentClient uploads files dropped on the bubble to the desk attachments
// endpoint. One request per file, multipart field name "file", filename as the
// file's base name; the server sanitises and caps the stored copy.
type attachmentClient struct {
	baseURL string
	token   func() string
	client  *http.Client
	maxSize int64
}

const defaultAttachmentMaxBytes = 50 << 20 // 50 MB, matching the server cap

func newAttachmentClient(baseURL string, token func() string) *attachmentClient {
	return &attachmentClient{
		baseURL: baseURL,
		token:   token,
		client:  &http.Client{Timeout: 120 * time.Second},
		maxSize: defaultAttachmentMaxBytes,
	}
}

// uploadResult summarises one drop without carrying any file name or content,
// which keeps it safe to log.
type uploadResult struct {
	Uploaded int
	Skipped  int
	Failed   int
}

func (c *attachmentClient) uploadFiles(ctx context.Context, paths []string) uploadResult {
	var res uploadResult
	for _, path := range paths {
		info, err := os.Stat(path)
		if err != nil || info.IsDir() || info.Size() > c.maxSize {
			res.Skipped++
			continue
		}
		if err := c.uploadOne(ctx, path); err != nil {
			res.Failed++
			continue
		}
		res.Uploaded++
	}
	return res
}

// uploadOne streams one file as multipart/form-data with an exact
// Content-Length. The preamble and footer are produced by multipart.Writer (so
// filename escaping matches the standard) and the file itself is streamed in
// between, never buffered whole. A known length keeps the request acceptable to
// simple server handlers that reject chunked bodies.
func (c *attachmentClient) uploadOne(ctx context.Context, path string) error {
	file, err := os.Open(path)
	if err != nil {
		return err
	}
	defer file.Close()
	info, err := file.Stat()
	if err != nil {
		return err
	}
	size := info.Size()

	var frame bytes.Buffer
	mw := multipart.NewWriter(&frame)
	if _, err := mw.CreateFormFile("file", filepath.Base(path)); err != nil {
		return err
	}
	boundary := mw.Boundary()
	if err := mw.Close(); err != nil {
		return err
	}
	footerLen := len(boundary) + 8 // CRLF + "--" + boundary + "--" + CRLF
	all := frame.Bytes()
	if len(all) < footerLen {
		return fmt.Errorf("attachments: marco multipart inválido")
	}
	preamble := all[:len(all)-footerLen]
	footer := all[len(all)-footerLen:]
	body := io.MultiReader(bytes.NewReader(preamble), file, bytes.NewReader(footer))

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.baseURL+deskAttachmentsPath, body)
	if err != nil {
		return err
	}
	req.ContentLength = int64(len(preamble)) + size + int64(len(footer))
	req.Header.Set("Content-Type", mw.FormDataContentType())
	if token := c.token(); token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}

	resp, err := c.client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	// Drain a bounded amount so the connection can be reused; the body is not
	// inspected (it may name the stored file, which must not reach logs).
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4*1024))
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("attachments: HTTP %d", resp.StatusCode)
	}
	return nil
}
