package main

import (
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

func (c *attachmentClient) uploadOne(ctx context.Context, path string) error {
	file, err := os.Open(path)
	if err != nil {
		return err
	}
	defer file.Close()

	pr, pw := io.Pipe()
	mw := multipart.NewWriter(pw)
	contentType := mw.FormDataContentType()
	go func() {
		part, err := mw.CreateFormFile("file", filepath.Base(path))
		if err != nil {
			pw.CloseWithError(err)
			return
		}
		if _, err := io.Copy(part, file); err != nil {
			pw.CloseWithError(err)
			return
		}
		if err := mw.Close(); err != nil {
			pw.CloseWithError(err)
			return
		}
		pw.Close()
	}()

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.baseURL+deskAttachmentsPath, pr)
	if err != nil {
		pr.CloseWithError(err)
		return err
	}
	req.Header.Set("Content-Type", contentType)
	if token := c.token(); token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}

	resp, err := c.client.Do(req)
	if err != nil {
		pr.CloseWithError(err)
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
