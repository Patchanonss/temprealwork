package simulator

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestFlakyAndAuthenticatedReceipts(t *testing.T) {
	mux := http.NewServeMux()
	New("secret").Register(mux)
	for attempt, want := range map[string]int{"1": 503, "2": 204} {
		r := httptest.NewRequest("POST", "/simulator/webhooks/merchant/flaky", strings.NewReader("{}"))
		r.Header.Set("X-Meridian-Attempt", attempt)
		r.Header.Set("X-Meridian-Event", "event")
		w := httptest.NewRecorder()
		mux.ServeHTTP(w, r)
		if w.Code != want {
			t.Errorf("attempt %s got %d", attempt, w.Code)
		}
	}
	r := httptest.NewRequest("GET", "/simulator/webhooks/merchant/received", nil)
	w := httptest.NewRecorder()
	mux.ServeHTTP(w, r)
	if w.Code != 401 {
		t.Fatal(w.Code)
	}
	r.Header.Set("X-Notification-Secret", "secret")
	w = httptest.NewRecorder()
	mux.ServeHTTP(w, r)
	if w.Code != 200 || !strings.Contains(w.Body.String(), "\"attempt\":2") {
		t.Fatal(w.Code, w.Body.String())
	}
}
