// SPDX-License-Identifier: AGPL-3.0-only
// Command puremail-pushd runs a lightweight, self-hosted, zero-knowledge push relay server
// for PureMail Android clients.
package main

import (
	"context"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"sync"
	"syscall"
	"time"
)

type registerRequest struct {
	Endpoint string `json:"endpoint"`
	Mode     string `json:"mode"`
}

type unregisterRequest struct {
	Endpoint string `json:"endpoint"`
}

type deviceRecord struct {
	Endpoint     string    `json:"endpoint"`
	Mode         string    `json:"mode"`
	RegisteredAt time.Time `json:"registered_at"`
}

type relayServer struct {
	authToken string

	mu      sync.RWMutex
	devices map[string]deviceRecord
}

func newRelayServer(authToken string) *relayServer {
	return &relayServer{
		authToken: strings.TrimSpace(authToken),
		devices:   make(map[string]deviceRecord),
	}
}

func (s *relayServer) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", s.withAuth(s.handleHealthz))
	mux.HandleFunc("POST /v1/devices/register", s.withAuth(s.handleRegister))
	mux.HandleFunc("POST /v1/devices/unregister", s.withAuth(s.handleUnregister))
	return mux
}

func (s *relayServer) withAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if s.authToken != "" {
			header := r.Header.Get("Authorization")
			const prefix = "Bearer "
			if !strings.HasPrefix(header, prefix) {
				writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "missing bearer token"})
				return
			}
			provided := strings.TrimSpace(strings.TrimPrefix(header, prefix))
			if subtle.ConstantTimeCompare([]byte(provided), []byte(s.authToken)) != 1 {
				writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "invalid bearer token"})
				return
			}
		}
		next(w, r)
	}
}

func (s *relayServer) handleHealthz(w http.ResponseWriter, _ *http.Request) {
	s.mu.RLock()
	count := len(s.devices)
	s.mu.RUnlock()

	writeJSON(w, http.StatusOK, map[string]any{
		"status":             "ok",
		"service":            "puremail-pushd",
		"registered_devices": count,
	})
}

func (s *relayServer) handleRegister(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, 16*1024)
	var req registerRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid JSON body"})
		return
	}
	endpoint := strings.TrimSpace(req.Endpoint)
	if endpoint == "" {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "endpoint is required"})
		return
	}
	mode := strings.TrimSpace(req.Mode)
	if mode == "" {
		mode = "unified_push"
	}

	rec := deviceRecord{
		Endpoint:     endpoint,
		Mode:         mode,
		RegisteredAt: time.Now().UTC(),
	}
	s.mu.Lock()
	s.devices[endpoint] = rec
	s.mu.Unlock()

	writeJSON(w, http.StatusOK, map[string]any{
		"status": "registered",
		"device": rec,
	})
}

func (s *relayServer) handleUnregister(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, 16*1024)
	var req unregisterRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid JSON body"})
		return
	}
	endpoint := strings.TrimSpace(req.Endpoint)
	if endpoint == "" {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "endpoint is required"})
		return
	}

	s.mu.Lock()
	_, existed := s.devices[endpoint]
	delete(s.devices, endpoint)
	s.mu.Unlock()

	writeJSON(w, http.StatusOK, map[string]any{
		"status":  "unregistered",
		"removed": existed,
	})
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func main() {
	listenAddr := strings.TrimSpace(os.Getenv("LISTEN_ADDR"))
	if listenAddr == "" {
		listenAddr = ":8080"
	}
	authToken := os.Getenv("AUTH_TOKEN")
	if strings.TrimSpace(authToken) == "" {
		log.Println("WARNING: AUTH_TOKEN is empty; endpoints are unauthenticated")
	}

	srv := &http.Server{
		Addr:              listenAddr,
		Handler:           newRelayServer(authToken).routes(),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       10 * time.Second,
		WriteTimeout:      10 * time.Second,
		IdleTimeout:       60 * time.Second,
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	go func() {
		log.Printf("puremail-pushd listening on %s", listenAddr)
		if err := srv.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Fatalf("http server error: %v", err)
		}
	}()

	<-ctx.Done()
	log.Println("shutting down puremail-pushd...")
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil {
		log.Printf("graceful shutdown error: %v", err)
	}
}
