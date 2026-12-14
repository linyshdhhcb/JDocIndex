package jdocindex

import (
	"context"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestCustomBudget(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte("{}"))
	}))
	defer server.Close()
	for _, max := range []int{1, 2} {
		client, err := NewWithResponseLimit(server.URL, "test", max)
		if err != nil {
			t.Fatal(err)
		}
		_, err = client.Health(context.Background())
		if (err == nil) != (max == 2) {
			t.Fatal(max, err)
		}
	}
}

func TestOversizedResponse(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write(make([]byte, (16<<20)+1))
	}))
	defer server.Close()
	client, err := New(server.URL, "test")
	if err != nil {
		t.Fatal(err)
	}
	if _, err = client.Health(context.Background()); err == nil || err.Error() != "response too large" {
		t.Fatal(err)
	}
}

func TestClient(t *testing.T) {
	const id = "160420e5-dd1c-4eaf-8eb6-069b459062d7"
	const path = "/v1/jobs/" + id
	calls := make(chan string, 12)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		key := r.Method + " " + r.URL.EscapedPath()
		calls <- key
		auth := r.Header.Get("Authorization")
		if (r.URL.Path == "/health" && auth != "") || (r.URL.Path != "/health" && auth != "Bearer test") {
			t.Error("wrong authentication for", key)
		}
		switch key {
		case "POST /v1/index-jobs":
			data, _ := io.ReadAll(r.Body)
			if string(data) != "\x00\xff" || r.Header.Get("Idempotency-Key") != "submit" ||
				r.Header.Get("Content-Type") != "application/octet-stream" || r.Header.Get("X-Source-Key") != "p/a+b" {
				t.Error("invalid document upload")
			}
			io.WriteString(w, `{"status":"UNCHANGED","jobId":null}`)
		case "POST " + path + "/retry":
			w.WriteHeader(400)
			io.WriteString(w, `{"errorCode":"INVALID_REQUEST"}`)
		case "POST /v1/search":
			io.WriteString(w, `[{"content":"001.50 bar","provenance":{"page":2}}]`)
		case "DELETE /v1/sources/p%2Fa+b":
			io.WriteString(w, `{"status":"DELETED","revision":2}`)
		default:
			io.WriteString(w, "{}")
		}
	}))
	defer server.Close()
	client, err := New(server.URL, "test")
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	check := func(err error, route string) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
		if got := <-calls; got != route {
			t.Fatalf("got %s, want %s", got, route)
		}
	}
	_, err = client.Health(ctx)
	check(err, "GET /health")
	_, err = client.CreateCollection(ctx, "docs")
	check(err, "POST /v1/collections")
	sub, err := client.Submit(ctx, "docs", "p/a+b", "valve.txt", []byte{0, 255}, "submit")
	check(err, "POST /v1/index-jobs")
	if sub.JobID != nil || sub.Status != "UNCHANGED" {
		t.Fatal(sub)
	}
	_, err = client.GetJob(ctx, id)
	check(err, "GET "+path)
	_, err = client.Review(ctx, id, ReviewRequest{Decision: "REJECT", Reason: "bad file"}, "review")
	check(err, "POST "+path+"/review")
	_, err = client.Cancel(ctx, id)
	check(err, "POST "+path+"/cancel")
	_, err = client.Retry(ctx, id, "retry")
	var failure *APIError
	if !errors.As(err, &failure) || failure.Status != 400 || failure.Code != "INVALID_REQUEST" {
		t.Fatal(err)
	}
	check(nil, "POST "+path+"/retry")
	hits, err := client.Search(ctx, "docs", "pressure", 5)
	check(err, "POST /v1/search")
	if len(hits) != 1 || hits[0].Content != "001.50 bar" {
		t.Fatal(hits)
	}
	deleted, err := client.DeleteSource(ctx, "docs", "p/a+b", "del")
	check(err, "DELETE /v1/sources/p%2Fa+b")
	if deleted.Revision != 2 {
		t.Fatal(deleted)
	}
}

func TestNoRedirect(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/v1/search" {
			t.Error("unexpected redirect")
			return
		}
		http.Redirect(w, r, "/redirected", http.StatusTemporaryRedirect)
	}))
	defer server.Close()
	client, err := New(server.URL, "test")
	if err != nil {
		t.Fatal(err)
	}
	_, err = client.Search(context.Background(), "docs", "valve", 1)
	var failure *APIError
	if !errors.As(err, &failure) || failure.Status != 307 {
		t.Fatal(err)
	}
}
