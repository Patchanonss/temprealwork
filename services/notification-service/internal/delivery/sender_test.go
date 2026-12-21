package delivery

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestSenderSignsAndRestrictsOrigin(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		mac := hmac.New(sha256.New, []byte("secret"))
		_, _ = mac.Write([]byte(r.Header.Get("X-Meridian-Timestamp") + "." + string(body)))
		if r.Header.Get("X-Meridian-Signature") != hex.EncodeToString(mac.Sum(nil)) {
			t.Error("incorrect signature")
		}
		if r.Header.Get("X-Meridian-Attempt") != "2" {
			t.Error("missing attempt")
		}
		w.WriteHeader(503)
	}))
	defer server.Close()
	sender, err := NewSender(server.URL)
	if err != nil {
		t.Fatal(err)
	}
	result := sender.Send(context.Background(), Lease{URL: server.URL, Body: "{}", SigningSecret: "secret", EventID: "event", LeaseToken: "lease", AttemptNumber: 2})
	if result.StatusCode == nil || *result.StatusCode != 503 || result.Error == nil {
		t.Fatalf("bad response: %+v", result)
	}
	result = sender.Send(context.Background(), Lease{URL: "http://example.com/", LeaseToken: "lease"})
	if result.StatusCode != nil || result.Error == nil {
		t.Fatalf("origin allowed: %+v", result)
	}
}
