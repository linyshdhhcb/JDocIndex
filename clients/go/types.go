package jdocindex

import "encoding/json"

type Health struct {
	Status string `json:"status"`
}

type Collection struct {
	ID             string `json:"id"`
	Namespace      string `json:"namespace"`
	Name           string `json:"name"`
	ModelID        string `json:"modelId"`
	ModelDigest    string `json:"modelDigest"`
	Dimensions     int    `json:"dimensions"`
	ProfileHash    string `json:"profileHash"`
	MaxInputTokens *int   `json:"maxInputTokens"`
}

type Submission struct {
	Status     string  `json:"status"`
	SourceID   string  `json:"sourceId"`
	Generation int64   `json:"generation"`
	JobID      *string `json:"jobId"`
}

type Job struct {
	ID                  string  `json:"id"`
	SourceID            string  `json:"sourceId"`
	SourceKey           string  `json:"sourceKey"`
	Collection          string  `json:"collection"`
	Generation          int64   `json:"generation"`
	DispatchSeq         int64   `json:"dispatchSeq"`
	Status              string  `json:"status"`
	BusinessStatus      string  `json:"businessStatus"`
	ErrorCode           *string `json:"errorCode"`
	DeliveryStatus      *string `json:"deliveryStatus"`
	Active              bool    `json:"active"`
	DeliveryAttempts    int     `json:"deliveryAttempts"`
	LastDeliveryError   *string `json:"lastDeliveryError"`
	ArtifactRef         *string `json:"artifactRef"`
	QualityReportSHA256 *string `json:"qualityReportSha256"`
	CompletedChunks     int     `json:"completedChunks"`
	ChunkCount          int     `json:"chunkCount"`
	Stage               string  `json:"stage"`
	QueueSnapshot       string  `json:"queueSnapshot"`
	Recoveries          int     `json:"recoveries"`
}

type ReviewRequest struct {
	Decision   string `json:"decision"`
	ReportHash string `json:"reportHash"`
	Actor      string `json:"actor"`
	Reason     string `json:"reason,omitempty"`
}

type Review struct {
	JobID               string  `json:"jobId"`
	Generation          int64   `json:"generation"`
	QualityReportSHA256 string  `json:"qualityReportSha256"`
	Decision            string  `json:"decision"`
	Actor               string  `json:"actor"`
	RequestKey          string  `json:"requestKey"`
	Reason              *string `json:"reason"`
	DispatchSeq         *int64  `json:"dispatchSeq"`
	CreatedAt           string  `json:"createdAt"`
}

type Cancellation struct {
	ID     string `json:"id"`
	Status string `json:"status"`
}

type Recovery struct {
	JobID       string `json:"jobId"`
	DispatchSeq int64  `json:"dispatchSeq"`
	Reason      string `json:"reason"`
	Remaining   int    `json:"remaining"`
}

type Hit struct {
	ChunkID        string          `json:"chunkId"`
	SourceKey      string          `json:"sourceKey"`
	Generation     int64           `json:"generation"`
	Ordinal        int             `json:"ordinal"`
	Content        string          `json:"content"`
	Provenance     json.RawMessage `json:"provenance"`
	CosineDistance float64         `json:"cosineDistance"`
}

type Deletion struct {
	Status   string `json:"status"`
	SourceID string `json:"sourceId"`
	Revision int64  `json:"revision"`
}
