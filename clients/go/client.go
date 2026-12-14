// Package jdocindex calls the JDocIndex HTTP service using the Go standard library.
package jdocindex

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"
)

type Client struct {
	maxResponse int
	collection  string
	origin      string
	token       string
	http        *http.Client
}

type APIError struct {
	Status int
	Code   string
}

func (e *APIError) Error() string {
	return fmt.Sprintf("JDocIndex HTTP %d: %s", e.Status, e.Code)
}

func validHeader(s string) bool {
	if s == "" || strings.TrimSpace(s) != s {
		return false
	}
	for _, r := range s {
		if r < 32 || r > 126 {
			return false
		}
	}
	return true
}

// New creates a client for a trusted HTTP(S) origin. Redirects are never followed.
func New(origin, token string) (*Client, error) {
	return NewWithResponseLimit(origin, token, 16<<20)
}

// NewWithResponseLimit bounds a successful response in bytes before decoding.
func NewWithResponseLimit(origin, token string, maxBytes int) (*Client, error) {
	if maxBytes < 1 || maxBytes > 256<<20 {
		return nil, errors.New("invalid response budget")
	}
	u, err := url.Parse(origin)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Hostname() == "" || u.User != nil ||
		u.RawQuery != "" || u.ForceQuery || u.Fragment != "" || (u.Path != "" && u.Path != "/") {
		return nil, errors.New("expected an HTTP(S) origin without credentials, query or path")
	}
	if !validHeader(token) {
		return nil, errors.New("expected a printable ASCII token")
	}
	return &Client{maxResponse: maxBytes, origin: u.Scheme + "://" + u.Host, token: token, http: &http.Client{
		Timeout:       65 * time.Second,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}}, nil
}

// WithCollection binds job requests to a collection for JDBC authentication.
func (c *Client) WithCollection(name string) (*Client, error) {
	if !validHeader(name) {
		return nil, errors.New("invalid collection")
	}
	bound := *c
	bound.collection = name
	return &bound, nil
}

func request[T any](ctx context.Context, c *Client, method, path string, data any, headers map[string]string) (T, error) {
	var value T
	var body io.Reader
	var contentType string
	switch input := data.(type) {
	case nil:
	case []byte:
		body = bytes.NewReader(input)
		contentType = "application/octet-stream"
	default:
		raw, err := json.Marshal(input)
		if err != nil {
			return value, err
		}
		body = bytes.NewReader(raw)
		contentType = "application/json"
	}
	req, err := http.NewRequestWithContext(ctx, method, c.origin+path, body)
	if err != nil {
		return value, err
	}
	if path != "/health" {
		if c.collection != "" {
			if other, ok := headers["X-Collection"]; ok && other != c.collection {
				return value, errors.New("collection mismatch")
			}
			req.Header.Set("X-Collection", c.collection)
		}
		req.Header.Set("Authorization", "Bearer "+c.token)
	}
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	for k, v := range headers {
		if !validHeader(v) {
			return value, fmt.Errorf("invalid %s header", k)
		}
		req.Header.Set(k, v)
	}
	res, err := c.http.Do(req)
	if err != nil {
		return value, err
	}
	defer res.Body.Close()
	if res.StatusCode < 200 || res.StatusCode >= 300 {
		var failure struct{ ErrorCode string }
		if err := json.NewDecoder(io.LimitReader(res.Body, 8192)).Decode(&failure); err != nil || failure.ErrorCode == "" {
			failure.ErrorCode = "HTTP_ERROR"
		}
		return value, &APIError{Status: res.StatusCode, Code: failure.ErrorCode}
	}
	limit := c.maxResponse
	payloadBytes, err := io.ReadAll(io.LimitReader(res.Body, int64(limit)+1))
	if err != nil {
		return value, err
	}
	if len(payloadBytes) > limit {
		return value, errors.New("response too large")
	}
	err = json.Unmarshal(payloadBytes, &value)
	return value, err
}

func (c *Client) Health(ctx context.Context) (Health, error) {
	return request[Health](ctx, c, "GET", "/health", nil, nil)
}

func (c *Client) CreateCollection(ctx context.Context, name string) (Collection, error) {
	return request[Collection](ctx, c, "POST", "/v1/collections", map[string]string{"name": name}, nil)
}

// Submit sends raw document bytes. An unchanged document returns a nil JobID.
func (c *Client) Submit(ctx context.Context, collection, sourceKey, filename string, content []byte, requestID string) (Submission, error) {
	return request[Submission](ctx, c, "POST", "/v1/index-jobs", content, map[string]string{
		"X-Collection": collection, "X-Source-Key": sourceKey, "X-Filename": filename, "Idempotency-Key": requestID,
	})
}

func jobPath(id string) string { return "/v1/jobs/" + url.PathEscape(id) }

func (c *Client) GetJob(ctx context.Context, id string) (Job, error) {
	return request[Job](ctx, c, "GET", jobPath(id), nil, nil)
}

func (c *Client) Cancel(ctx context.Context, id string) (Cancellation, error) {
	return request[Cancellation](ctx, c, "POST", jobPath(id)+"/cancel", nil, nil)
}

func (c *Client) Retry(ctx context.Context, id, requestID string) (Recovery, error) {
	return request[Recovery](ctx, c, "POST", jobPath(id)+"/retry", nil, map[string]string{"Idempotency-Key": requestID})
}

func (c *Client) Review(ctx context.Context, id string, review ReviewRequest, requestID string) (Review, error) {
	return request[Review](ctx, c, "POST", jobPath(id)+"/review", review, map[string]string{"Idempotency-Key": requestID})
}

func (c *Client) Search(ctx context.Context, collection, query string, limit int) ([]Hit, error) {
	return request[[]Hit](ctx, c, "POST", "/v1/search", map[string]any{"collection": collection, "query": query, "limit": limit}, map[string]string{"X-Collection": collection})
}

func (c *Client) DeleteSource(ctx context.Context, collection, sourceKey, requestID string) (Deletion, error) {
	return request[Deletion](ctx, c, "DELETE", "/v1/sources/"+url.PathEscape(sourceKey), nil,
		map[string]string{"X-Collection": collection, "Idempotency-Key": requestID})
}
