package main

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

// app stands in for the app's server: it keeps the last request it was sent.
func app(t *testing.T) (addr string, last func() *http.Request) {
	t.Helper()
	var got *http.Request
	var body []byte
	up := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ = io.ReadAll(r.Body)
		got = r
	}))
	t.Cleanup(up.Close)
	return up.Listener.Addr().String(), func() *http.Request {
		r := got.Clone(context.Background())
		r.Body = io.NopCloser(strings.NewReader(string(body)))
		return r
	}
}

func fromPeer(*http.Request) string { return "bob@example.com @ laptop" }

func proxies(addr string) map[string]http.Handler {
	return map[string]http.Handler{
		"tailnet": tailnetProxy(addr, "secret", fromPeer),
		"funnel":  publicProxy(addr, "secret", func(*http.Request) string { return "203.0.113.42" }),
		"ngrok":   ngrokProxy(addr, "secret"),
	}
}

func TestCallerCannotRemoveOurHeadersThroughConnection(t *testing.T) {
	addr, last := app(t)
	for name, h := range proxies(addr) {
		req := httptest.NewRequest("POST", "http://127.0.0.1/v2/run", strings.NewReader("{}"))
		req.Header.Set("X-Forwarded-For", "203.0.113.42")
		req.Header["Connection"] = []string{"close, X-VScreen-Tailnet, x-vscreen-peer", "X-AVS-Public, X-AVS-Public-Src"}
		h.ServeHTTP(httptest.NewRecorder(), req)
		got := last().Header
		if name == "tailnet" {
			if got.Get("X-VScreen-Tailnet") != "secret" || got.Get("X-VScreen-Peer") != fromPeer(nil) {
				t.Errorf("%s: a peer passes as a caller on this phone: %v", name, got)
			}
		} else if got.Get("X-AVS-Public") != "secret" || got.Get("X-AVS-Public-Src") != "203.0.113.42" {
			t.Errorf("%s: the source is lost: %v", name, got)
		}
	}
}

func TestCallerCannotSpoofOurHeaders(t *testing.T) {
	addr, last := app(t)
	for name, h := range proxies(addr) {
		req := httptest.NewRequest("POST", "http://phone.tailnet.ts.net/mcp?session=a%20b&x=1", strings.NewReader(`{"a":1}`))
		req.Header.Set("X-Forwarded-For", "198.51.100.99, 203.0.113.42")
		req.Header.Set("X-VScreen-Tailnet", "forged")
		req.Header.Add("X-VScreen-Tailnet", "forged again")
		req.Header.Set("X-VScreen-Peer", "alice@example.com")
		req.Header.Set("X-VScreen-Key", "main")
		req.Header.Set("X-AVS-Public", "forged")
		req.Header.Add("X-AVS-Public-Src", "192.0.2.1")
		req.Header["x-avs-custom"] = []string{"evil"}
		req.Header["X-VSCREEN-MIXED"] = []string{"evil"}
		req.Header.Set("Authorization", "Bearer real")
		h.ServeHTTP(httptest.NewRecorder(), req)
		r := last()
		want := map[string]string{"X-Avs-Public": "secret", "X-Avs-Public-Src": "203.0.113.42"}
		if name == "tailnet" {
			// A tailnet caller signs its requests with X-VScreen-* headers: those pass, the bridge's own do not.
			want = map[string]string{"X-Vscreen-Tailnet": "secret", "X-Vscreen-Peer": fromPeer(nil), "X-Vscreen-Key": "main", "X-Vscreen-Mixed": "evil"}
		}
		for k, v := range r.Header {
			lk := strings.ToLower(k)
			if strings.HasPrefix(lk, "x-avs-") || strings.HasPrefix(lk, "x-vscreen-") {
				if len(v) != 1 || want[k] != v[0] {
					t.Errorf("%s: %s = %q reached the app", name, k, v)
				}
				delete(want, k)
			}
		}
		if len(want) != 0 {
			t.Errorf("%s: missing %v", name, want)
		}
		body, _ := io.ReadAll(r.Body)
		if r.Host != "phone.tailnet.ts.net" || r.RequestURI != "/mcp?session=a%20b&x=1" || string(body) != `{"a":1}` || r.Header.Get("Authorization") != "Bearer real" {
			t.Errorf("%s: the request was changed: host %q, %q, body %q", name, r.Host, r.RequestURI, body)
		}
	}
}
