package main

import (
	"net/http"
	"net/http/httputil"
	"net/url"
	"strings"
)

// Every way in from another device ends here: tailnet peers go to the app's server, the public internet (Funnel,
// ngrok) to its public server, both on 127.0.0.1. What the app knows about a caller is what these proxies write.
//
// Rewrite, not Director: after a Director returns, ReverseProxy removes the headers the caller named in its own
// Connection header, ours included. "Connection: X-VScreen-Tailnet" made a peer look like a caller on this phone.

// appProxy forwards to target, keeping the Host the caller used (the app checks that it named this node). mark sets
// our headers on pr.Out.
func appProxy(target string, mark func(pr *httputil.ProxyRequest)) *httputil.ReverseProxy {
	to := &url.URL{Scheme: "http", Host: target}
	return &httputil.ReverseProxy{
		FlushInterval: -1,
		Rewrite: func(pr *httputil.ProxyRequest) {
			pr.SetURL(to)
			pr.Out.Host = pr.In.Host
			mark(pr)
		},
	}
}

// tailnetProxy marks a request as coming from the tailnet and names the peer (who).
func tailnetProxy(target, secret string, who func(*http.Request) string) *httputil.ReverseProxy {
	return appProxy(target, func(pr *httputil.ProxyRequest) {
		h := pr.Out.Header
		for k := range h {
			if strings.HasPrefix(strings.ToLower(k), "x-avs-") {
				delete(h, k)
			}
		}
		h.Set("X-VScreen-Tailnet", secret)
		h.Set("X-VScreen-Peer", who(pr.In))
	})
}

// publicProxy marks a request as public. src is the caller's address ("" when it is not known).
func publicProxy(target, secret string, src func(*http.Request) string) *httputil.ReverseProxy {
	return appProxy(target, func(pr *httputil.ProxyRequest) {
		h := pr.Out.Header
		stripInternalHeaders(h)
		h.Set("X-AVS-Public", secret)
		if s := src(pr.In); s != "" {
			h.Set("X-AVS-Public-Src", s)
		}
	})
}

// stripInternalHeaders drops every X-VScreen-* and X-AVS-* header of the caller, so a public caller can neither
// spoof the bridge's headers nor present a local token.
func stripInternalHeaders(h http.Header) {
	for k := range h {
		lk := strings.ToLower(k)
		if strings.HasPrefix(lk, "x-vscreen-") || strings.HasPrefix(lk, "x-avs-") {
			delete(h, k)
		}
	}
}
