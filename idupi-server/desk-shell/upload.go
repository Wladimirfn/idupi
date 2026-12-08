package main

import (
	"context"
	"fmt"
	"io"
	"mime"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// attachmentClient uploads files dropped on the bubble to the desk attachments
// endpoint. One request per file, raw body, the base name in the `name` query
// parameter; the server sanitises and caps the stored copy.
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

// uploadOne streams one file as the raw request body, which is the desk
// attachments contract (G4a): the original name travels URL-encoded in the
// `name` query parameter and the type in Content-Type. The file is streamed,
// never buffered whole, with an exact Content-Length.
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

	target := c.baseURL + deskAttachmentsPath + "?name=" + url.QueryEscape(filepath.Base(path))
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, target, file)
	if err != nil {
		return err
	}
	req.ContentLength = info.Size()
	contentType := mime.TypeByExtension(strings.ToLower(filepath.Ext(path)))
	if contentType == "" {
		contentType = "application/octet-stream"
	}
	req.Header.Set("Content-Type", contentType)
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
