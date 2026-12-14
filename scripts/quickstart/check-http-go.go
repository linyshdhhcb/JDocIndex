// Used only by check-http-sdks.py in the disposable local demo.
package main

import (
	"context"
	"errors"
	"fmt"
	"os"
	"strings"
	"time"

	sdk "github.com/linyshdhhcb/JDocIndex/clients/go"
)

func must[T any](value T, err error) T {
	if err != nil {
		panic(err)
	}
	return value
}

func main() {
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	client := must(sdk.New("http://127.0.0.1:"+os.Args[1], os.Getenv("DOCINDEX_HTTP_TOKEN")))
	job := must(client.GetJob(ctx, os.Args[2]))
	if !job.Active || job.Collection != "sdk" || job.SourceKey != "pump/manual+1" || job.BusinessStatus != "PUBLISHED" {
		panic("expected published sample")
	}
	hits := must(client.Search(ctx, job.Collection, "pressure", 5))
	if len(hits) == 0 || !strings.Contains(hits[0].Content, "001.50 bar") {
		panic("Go search missed sample")
	}
	same := must(client.Submit(ctx, job.Collection, job.SourceKey, "pump.txt", []byte("Pump pressure is 001.50 bar."), "sdk-repeat"))
	if same.JobID != nil || same.Status != "UNCHANGED" {
		panic("invalid unchanged response")
	}
	_, err := client.Retry(ctx, job.ID, "sdk-no-retry")
	var apiError *sdk.APIError
	if !errors.As(err, &apiError) || apiError.Status != 400 || apiError.Code != "INVALID_REQUEST" {
		panic("unexpected retry response")
	}
	pending := must(client.Submit(ctx, job.Collection, "cancel", "other.txt", []byte("temporary document"), "sdk-cancel"))
	if pending.JobID == nil || must(client.Cancel(ctx, *pending.JobID)).Status != "CANCELLED" {
		panic("cancel failed")
	}
	deleted := must(client.DeleteSource(ctx, job.Collection, job.SourceKey, "sdk-remove"))
	if deleted.Status != "DELETED" || deleted.Revision <= job.Generation {
		panic("delete failed")
	}
	fmt.Println("Go SDK: published job, search, unchanged, rejected retry, cancel and encoded source deletion passed")
}
