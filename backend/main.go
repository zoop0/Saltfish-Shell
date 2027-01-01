package main

import (
	"bytes"
	"context"
	_ "embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/tianacloud/sdk-go/files"
	"github.com/tianacloud/sdk-go/function"
)

type instruction struct {
	ID             string   `json:"id"`
	Title          string   `json:"title"`
	Command        string   `json:"command"`
	Description    string   `json:"description,omitempty"`
	Steps          []string `json:"steps,omitempty"`
	CategoryID     string   `json:"categoryId,omitempty"`
	Official       bool     `json:"official"`
	ModifiesSystem bool     `json:"modifiesSystem"`
	UpdatedAt      int64    `json:"updatedAt"`
}

type category struct {
	ID        string `json:"id"`
	Title     string `json:"title"`
	UpdatedAt int64  `json:"updatedAt"`
}

type apkMeta struct {
	FileName  string `json:"fileName"`
	Parts     int    `json:"parts"`
	SizeBytes int64  `json:"sizeBytes"`
	SHA256    string `json:"sha256"`
	UpdatedAt int64  `json:"updatedAt"`
}

type completeRequest struct {
	UploadID    string `json:"uploadId"`
	Channel     string `json:"channel"`
	VersionName string `json:"versionName"`
	VersionCode int64  `json:"versionCode"`
	FileName    string `json:"fileName"`
	Changelog   string `json:"changelog"`
	Title       string `json:"title"`
	ForceUpdate bool   `json:"forceUpdate"`
	SizeBytes   int64  `json:"sizeBytes"`
	SHA256      string `json:"sha256"`
	Parts       int    `json:"parts"`
}

var (
	safeName = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,120}\.apk$`)
	hexSHA   = regexp.MustCompile(`^[0-9a-f]{64}$`)
	idSafe   = regexp.MustCompile(`^[A-Za-z0-9_-]{1,80}$`)
)

const statePrefix = "state/"

//go:embed ksu-devices.json
var embeddedKsuManifest []byte

//go:embed plugin-update.json
var embeddedPluginManifest []byte

func main() {
	mux := http.NewServeMux()
	mux.HandleFunc("/health", withCORS(handleHealth))
	mux.HandleFunc("/state", withCORS(handleState))
	mux.HandleFunc("/manifest/", withCORS(handleManifest))
	mux.HandleFunc("/ksu-manifest/", withCORS(handleKsuManifest))
	mux.HandleFunc("/plugin-manifest/", withCORS(handlePluginManifest))
	mux.HandleFunc("/instructions", withCORS(handleInstructions))
	mux.HandleFunc("/instructions/delete", withCORS(handleInstructionDelete))
	mux.HandleFunc("/instructions/reorder", withCORS(handleInstructionReorder))
	mux.HandleFunc("/categories", withCORS(handleCategories))
	mux.HandleFunc("/categories/delete", withCORS(handleCategoryDelete))
	mux.HandleFunc("/categories/reorder", withCORS(handleCategoryReorder))
	mux.HandleFunc("/announcement", withCORS(handleAnnouncement))
	mux.HandleFunc("/release/chunk", withCORS(handleReleaseChunk))
	mux.HandleFunc("/release/complete", withCORS(handleReleaseComplete))
	mux.HandleFunc("/release-meta", withCORS(handleReleaseMeta))
	mux.HandleFunc("/apk/", withCORS(handleApk))
	mux.HandleFunc("/ai/chat", withCORS(handleAIChat))
	mux.HandleFunc("/ai/config", withCORS(handleAIConfig))
	mux.HandleFunc("/ai/probe", withCORS(handleAIProbe))
	if err := http.ListenAndServe(":"+os.Getenv("PORT"), mux); err != nil {
		panic(err)
	}
}

func withCORS(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
		w.Header().Set("Access-Control-Allow-Headers", "Authorization, Content-Type, X-Requested-With")
		w.Header().Set("Access-Control-Max-Age", "86400")
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next(w, r)
	}
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeErr(w http.ResponseWriter, status int, message string) {
	writeJSON(w, status, map[string]any{"error": message})
}

func isNotFound(err error) bool {
	if err == nil {
		return false
	}
	var fe *files.Error
	if errors.As(err, &fe) && (fe.Code == "FILE_NOT_FOUND" || fe.StatusCode == http.StatusNotFound) {
		return true
	}
	return strings.Contains(err.Error(), "FILE_NOT_FOUND")
}

func fsPutJSON(ctx context.Context, path string, v any) error {
	body, err := json.Marshal(v)
	if err != nil {
		return err
	}
	client := function.Files()
	_, err = client.Put(ctx, path, bytes.NewReader(body), files.PutOptions{
		Size:        int64(len(body)),
		ContentType: "application/json; charset=utf-8",
		Overwrite:   true,
	})
	return err
}

func fsGetRaw(ctx context.Context, path string) ([]byte, bool, error) {
	client := function.Files()
	response, err := client.Get(ctx, path, files.GetOptions{})
	if err != nil {
		if isNotFound(err) {
			return nil, false, nil
		}
		return nil, false, err
	}
	defer response.Body.Close()
	data, err := io.ReadAll(io.LimitReader(response.Body, 8<<20))
	if err != nil {
		return nil, false, err
	}
	return data, true, nil
}

func fsGetJSON(ctx context.Context, path string, out any) (bool, error) {
	data, ok, err := fsGetRaw(ctx, path)
	if err != nil || !ok {
		return ok, err
	}
	if err := json.Unmarshal(data, out); err != nil {
		return false, err
	}
	return true, nil
}

func loadInstructions(ctx context.Context) ([]instruction, error) {
	var items []instruction
	ok, err := fsGetJSON(ctx, statePrefix+"instructions.json", &items)
	if err != nil {
		return []instruction{}, err
	}
	if !ok || items == nil {
		items = []instruction{}
	}
	return items, nil
}

func saveInstructions(ctx context.Context, items []instruction) error {
	if items == nil {
		items = []instruction{}
	}
	// The slice order is the store display order controlled by the admin reorder API.
	return fsPutJSON(ctx, statePrefix+"instructions.json", items)
}

func loadCategories(ctx context.Context) ([]category, error) {
	var items []category
	ok, err := fsGetJSON(ctx, statePrefix+"categories.json", &items)
	if err != nil {
		return []category{}, err
	}
	if !ok || items == nil {
		items = []category{}
	}
	return items, nil
}

func saveCategories(ctx context.Context, items []category) error {
	if items == nil {
		items = []category{}
	}
	// The slice order is the store category order controlled by the admin reorder API.
	return fsPutJSON(ctx, statePrefix+"categories.json", items)
}

func publicBaseURL() string {
	params, err := function.ReadConfig()
	if err != nil {
		return ""
	}
	value, err := params.Get("PUBLIC_BASE_URL")
	if err != nil {
		return ""
	}
	return strings.TrimRight(strings.TrimSpace(value), "/")
}

func handleHealth(w http.ResponseWriter, r *http.Request) {
	// Exercise the storage path so the health check proves real read/write capability.
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	client := function.Files()
	probe := []byte(fmt.Sprintf("ok:%d", time.Now().UnixMilli()))
	if _, err := client.Put(ctx, statePrefix+"health.txt", bytes.NewReader(probe), files.PutOptions{
		Size: int64(len(probe)), ContentType: "text/plain; charset=utf-8", Overwrite: true,
	}); err != nil {
		writeErr(w, http.StatusBadGateway, "storage write failed: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "service": "saltfish-backend", "time": time.Now().UnixMilli()})
}

func handleState(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeErr(w, http.StatusMethodNotAllowed, "GET only")
		return
	}
	ctx := r.Context()
	var stable, beta, announcement any
	if data, ok, err := fsGetRaw(ctx, statePrefix+"stable.json"); err == nil && ok {
		_ = json.Unmarshal(data, &stable)
	}
	if data, ok, err := fsGetRaw(ctx, statePrefix+"beta.json"); err == nil && ok {
		_ = json.Unmarshal(data, &beta)
	}
	if data, ok, err := fsGetRaw(ctx, statePrefix+"announcement.json"); err == nil && ok {
		_ = json.Unmarshal(data, &announcement)
	}
	items, err := loadInstructions(ctx)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	categories, err := loadCategories(ctx)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	var updatedAt int64
	for _, item := range items {
		if item.UpdatedAt > updatedAt {
			updatedAt = item.UpdatedAt
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"schema":       1,
		"stable":       stable,
		"beta":         beta,
		"announcement": announcement,
		"instructions": items,
		"categories":   categories,
		"updatedAt":    updatedAt,
	})
}

func handleKsuManifest(w http.ResponseWriter, r *http.Request) {
	channel := strings.TrimPrefix(r.URL.Path, "/ksu-manifest/")
	if channel != "stable" && channel != "latest" {
		writeErr(w, http.StatusNotFound, "unknown channel")
		return
	}
	if r.Method == http.MethodPost || r.Method == http.MethodPut {
		var payload map[string]any
		if err := json.NewDecoder(io.LimitReader(r.Body, 8<<20)).Decode(&payload); err != nil {
			writeErr(w, http.StatusBadRequest, "invalid json")
			return
		}
		payload["updatedAt"] = time.Now().UTC().Format(time.RFC3339)
		if err := fsPutJSON(r.Context(), statePrefix+"ksu-devices.json", payload); err != nil {
			writeErr(w, http.StatusBadGateway, "store ksu manifest failed: "+err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "updatedAt": payload["updatedAt"]})
		return
	}
	if r.Method != http.MethodGet {
		writeErr(w, http.StatusMethodNotAllowed, "GET or POST only")
		return
	}
	// Prefer live storage so the admin can publish a new manifest without redeploying.
	if raw, ok, err := fsGetRaw(r.Context(), statePrefix+"ksu-devices.json"); err == nil && ok && len(bytes.TrimSpace(raw)) > 0 {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		_, _ = w.Write(raw)
		return
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(embeddedKsuManifest)
}

func handlePluginManifest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeErr(w, http.StatusMethodNotAllowed, "GET only")
		return
	}
	channel := strings.TrimPrefix(r.URL.Path, "/plugin-manifest/")
	if channel != "stable" && channel != "latest" {
		writeErr(w, http.StatusNotFound, "unknown channel")
		return
	}
	if raw, ok, err := fsGetRaw(r.Context(), statePrefix+"plugin-update.json"); err == nil && ok && len(bytes.TrimSpace(raw)) > 0 {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		_, _ = w.Write(raw)
		return
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(embeddedPluginManifest)
}

func handleManifest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeErr(w, http.StatusMethodNotAllowed, "GET only")
		return
	}
	channel := strings.TrimPrefix(r.URL.Path, "/manifest/")
	if channel != "stable" && channel != "beta" {
		writeErr(w, http.StatusNotFound, "unknown channel")
		return
	}
	raw, ok, err := fsGetRaw(r.Context(), statePrefix+channel+".json")
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	if !ok || len(bytes.TrimSpace(raw)) == 0 {
		writeErr(w, http.StatusNotFound, "not published")
		return
	}
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	_, _ = w.Write(raw)
}

func handleAnnouncement(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		raw, ok, err := fsGetRaw(r.Context(), statePrefix+"announcement.json")
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		if !ok {
			writeErr(w, http.StatusNotFound, "not configured")
			return
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_, _ = w.Write(raw)
	case http.MethodPost:
		var payload map[string]any
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&payload); err != nil {
			writeErr(w, http.StatusBadRequest, "invalid json")
			return
		}
		payload["updatedAt"] = time.Now().UnixMilli()
		if err := fsPutJSON(r.Context(), statePrefix+"announcement.json", payload); err != nil {
			writeErr(w, http.StatusBadGateway, "store announcement failed: "+err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "announcement": payload})
	default:
		writeErr(w, http.StatusMethodNotAllowed, "GET or POST only")
	}
}

func handleInstructions(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	switch r.Method {
	case http.MethodGet:
		items, err := loadInstructions(ctx)
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		categories, err := loadCategories(ctx)
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"schema": 2, "items": items, "categories": categories})
	case http.MethodPost:
		var req struct {
			ID             string   `json:"id"`
			Title          string   `json:"title"`
			Command        string   `json:"command"`
			Description    string   `json:"description"`
			Steps          []string `json:"steps"`
			CategoryID     string   `json:"categoryId"`
			Official       bool     `json:"official"`
			ModifiesSystem bool     `json:"modifiesSystem"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&req); err != nil {
			writeErr(w, http.StatusBadRequest, "invalid json")
			return
		}
		req.Title = strings.TrimSpace(req.Title)
		req.Command = strings.TrimSpace(req.Command)
		if req.Title == "" || req.Command == "" {
			writeErr(w, http.StatusBadRequest, "title and command are required")
			return
		}
		if len(req.Title) > 120 || len(req.Command) > 8000 {
			writeErr(w, http.StatusBadRequest, "title or command too long")
			return
		}
		items, err := loadInstructions(ctx)
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		steps := make([]string, 0, len(req.Steps))
		for _, step := range req.Steps {
			step = strings.TrimSpace(step)
			if step != "" {
				steps = append(steps, step)
			}
		}
		now := time.Now().UnixMilli()
		item := instruction{
			ID:             "ins-" + strconv.FormatInt(now, 10),
			Title:          req.Title,
			Command:        req.Command,
			Description:    strings.TrimSpace(req.Description),
			Steps:          steps,
			CategoryID:     strings.TrimSpace(req.CategoryID),
			Official:       req.Official,
			ModifiesSystem: req.ModifiesSystem,
			UpdatedAt:      now,
		}
		if idSafe.MatchString(req.ID) {
			item.ID = req.ID
		}
		replaced := false
		for i := range items {
			if items[i].ID == item.ID {
				items[i] = item
				replaced = true
				break
			}
		}
		if !replaced {
			items = append(items, item)
		}
		if err := saveInstructions(ctx, items); err != nil {
			writeErr(w, http.StatusBadGateway, "store instructions failed: "+err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "item": item, "items": items})
	default:
		writeErr(w, http.StatusMethodNotAllowed, "GET or POST only")
	}
}

func handleInstructionReorder(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var req struct {
		IDs []string `json:"ids"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&req); err != nil || len(req.IDs) == 0 {
		writeErr(w, http.StatusBadRequest, "ids are required")
		return
	}
	items, err := loadInstructions(r.Context())
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	byID := make(map[string]instruction, len(items))
	for _, item := range items {
		byID[item.ID] = item
	}
	ordered := make([]instruction, 0, len(items))
	seen := make(map[string]bool, len(items))
	for _, id := range req.IDs {
		id = strings.TrimSpace(id)
		if id == "" || seen[id] {
			continue
		}
		if item, ok := byID[id]; ok {
			ordered = append(ordered, item)
			seen[id] = true
		}
	}
	for _, item := range items {
		if !seen[item.ID] {
			ordered = append(ordered, item)
		}
	}
	if err := saveInstructions(r.Context(), ordered); err != nil {
		writeErr(w, http.StatusBadGateway, "store instructions failed: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "items": ordered})
}

func handleInstructionDelete(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&req); err != nil || strings.TrimSpace(req.ID) == "" {
		writeErr(w, http.StatusBadRequest, "id is required")
		return
	}
	items, err := loadInstructions(r.Context())
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	filtered := make([]instruction, 0, len(items))
	for _, item := range items {
		if item.ID != req.ID {
			filtered = append(filtered, item)
		}
	}
	if err := saveInstructions(r.Context(), filtered); err != nil {
		writeErr(w, http.StatusBadGateway, "store instructions failed: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "items": filtered})
}

func handleCategories(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	switch r.Method {
	case http.MethodGet:
		items, err := loadCategories(ctx)
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"schema": 1, "items": items})
	case http.MethodPost:
		var req struct {
			ID    string `json:"id"`
			Title string `json:"title"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&req); err != nil {
			writeErr(w, http.StatusBadRequest, "invalid json")
			return
		}
		req.Title = strings.TrimSpace(req.Title)
		if req.Title == "" {
			writeErr(w, http.StatusBadRequest, "title is required")
			return
		}
		if len(req.Title) > 60 {
			writeErr(w, http.StatusBadRequest, "title too long")
			return
		}
		items, err := loadCategories(ctx)
		if err != nil {
			writeErr(w, http.StatusBadGateway, err.Error())
			return
		}
		now := time.Now().UnixMilli()
		item := category{ID: "cat-" + strconv.FormatInt(now, 10), Title: req.Title, UpdatedAt: now}
		if idSafe.MatchString(req.ID) {
			item.ID = req.ID
		}
		replaced := false
		for i := range items {
			if items[i].ID == item.ID {
				items[i] = item
				replaced = true
				break
			}
		}
		if !replaced {
			items = append(items, item)
		}
		if err := saveCategories(ctx, items); err != nil {
			writeErr(w, http.StatusBadGateway, "store categories failed: "+err.Error())
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "item": item, "items": items})
	default:
		writeErr(w, http.StatusMethodNotAllowed, "GET or POST only")
	}
}

func handleCategoryReorder(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var req struct {
		IDs []string `json:"ids"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&req); err != nil || len(req.IDs) == 0 {
		writeErr(w, http.StatusBadRequest, "ids are required")
		return
	}
	items, err := loadCategories(r.Context())
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	byID := make(map[string]category, len(items))
	for _, item := range items {
		byID[item.ID] = item
	}
	ordered := make([]category, 0, len(items))
	seen := make(map[string]bool, len(items))
	for _, id := range req.IDs {
		id = strings.TrimSpace(id)
		if id == "" || seen[id] {
			continue
		}
		if item, ok := byID[id]; ok {
			ordered = append(ordered, item)
			seen[id] = true
		}
	}
	for _, item := range items {
		if !seen[item.ID] {
			ordered = append(ordered, item)
		}
	}
	if err := saveCategories(r.Context(), ordered); err != nil {
		writeErr(w, http.StatusBadGateway, "store categories failed: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "items": ordered})
}

func handleCategoryDelete(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var req struct {
		ID string `json:"id"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&req); err != nil || strings.TrimSpace(req.ID) == "" {
		writeErr(w, http.StatusBadRequest, "id is required")
		return
	}
	items, err := loadCategories(r.Context())
	if err != nil {
		writeErr(w, http.StatusBadGateway, err.Error())
		return
	}
	filtered := make([]category, 0, len(items))
	for _, item := range items {
		if item.ID != req.ID {
			filtered = append(filtered, item)
		}
	}
	if err := saveCategories(r.Context(), filtered); err != nil {
		writeErr(w, http.StatusBadGateway, "store categories failed: "+err.Error())
		return
	}
	// Detach instructions from the deleted category so they remain usable under 未分类.
	instrs, err := loadInstructions(r.Context())
	if err == nil {
		changed := false
		for i := range instrs {
			if instrs[i].CategoryID == req.ID {
				instrs[i].CategoryID = ""
				changed = true
			}
		}
		if changed {
			_ = saveInstructions(r.Context(), instrs)
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "items": filtered})
}

func partPath(fileName string, index int) string {
	return fmt.Sprintf("apk/%s.part%03d", fileName, index)
}

func metaStatePath(fileName string) string {
	return statePrefix + "apk_meta_" + fileName + ".json"
}

func handleReleaseChunk(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	fileName := r.URL.Query().Get("fileName")
	if !safeName.MatchString(fileName) {
		writeErr(w, http.StatusBadRequest, "invalid fileName")
		return
	}
	index, err := strconv.Atoi(r.URL.Query().Get("index"))
	if err != nil || index < 0 || index > 10000 {
		writeErr(w, http.StatusBadRequest, "invalid index")
		return
	}
	body, err := io.ReadAll(io.LimitReader(r.Body, 8<<20))
	if err != nil {
		writeErr(w, http.StatusBadRequest, "read chunk failed")
		return
	}
	if len(body) == 0 {
		writeErr(w, http.StatusBadRequest, "empty chunk")
		return
	}
	client := function.Files()
	receipt, err := client.Put(r.Context(), partPath(fileName, index), bytes.NewReader(body), files.PutOptions{
		Size:        int64(len(body)),
		ContentType: "application/octet-stream",
		Overwrite:   true,
	})
	if err != nil {
		writeErr(w, http.StatusBadGateway, "store chunk failed: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "index": index, "bytes": len(body), "path": receipt.Path})
}

func handleReleaseComplete(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var req completeRequest
	if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "invalid json")
		return
	}
	if req.Channel != "stable" && req.Channel != "beta" {
		writeErr(w, http.StatusBadRequest, "invalid channel")
		return
	}
	if !safeName.MatchString(req.FileName) {
		writeErr(w, http.StatusBadRequest, "invalid fileName")
		return
	}
	req.VersionName = strings.TrimSpace(req.VersionName)
	if req.VersionName == "" || req.VersionCode <= 0 {
		writeErr(w, http.StatusBadRequest, "versionName and versionCode required")
		return
	}
	req.SHA256 = strings.ToLower(strings.TrimSpace(req.SHA256))
	if !hexSHA.MatchString(req.SHA256) {
		writeErr(w, http.StatusBadRequest, "invalid sha256")
		return
	}
	if req.Parts <= 0 || req.Parts > 10000 || req.SizeBytes <= 0 || req.SizeBytes > 300<<20 {
		writeErr(w, http.StatusBadRequest, "invalid parts or size")
		return
	}
	baseURL := publicBaseURL()
	if baseURL == "" {
		writeErr(w, http.StatusInternalServerError, "PUBLIC_BASE_URL not configured")
		return
	}
	ctx := r.Context()
	client := function.Files()
	var total int64
	for i := 0; i < req.Parts; i++ {
		meta, err := client.Metadata(ctx, partPath(req.FileName, i))
		if err != nil {
			writeErr(w, http.StatusBadRequest, fmt.Sprintf("missing part %d: %v", i, err))
			return
		}
		total += meta.Size
	}
	if total != req.SizeBytes {
		writeErr(w, http.StatusBadRequest, fmt.Sprintf("part size mismatch: got %d expected %d", total, req.SizeBytes))
		return
	}
	now := time.Now().UnixMilli()
	meta := apkMeta{
		FileName:  req.FileName,
		Parts:     req.Parts,
		SizeBytes: req.SizeBytes,
		SHA256:    req.SHA256,
		UpdatedAt: now,
	}
	if err := fsPutJSON(ctx, metaStatePath(req.FileName), meta); err != nil {
		writeErr(w, http.StatusBadGateway, "store apk metadata failed: "+err.Error())
		return
	}
	changelog := strings.TrimSpace(req.Changelog)
	if changelog == "" {
		changelog = "上传新版本 APK：" + req.FileName
	}
	title := strings.TrimSpace(req.Title)
	if title == "" {
		title = fmt.Sprintf("Saltfish Shell %s (%d)", req.VersionName, req.VersionCode)
	}
	manifest := map[string]any{
		"schema":      1,
		"channel":     req.Channel,
		"status":      "published",
		"forceUpdate": req.ForceUpdate && req.Channel == "stable",
		"packageName": "com.sukisu.nova",
		"versionName": req.VersionName,
		"versionCode": req.VersionCode,
		"title":       title,
		"changelog":   changelog,
		"publishedAt": time.Now().UTC().Format(time.RFC3339),
		"apk": map[string]any{
			"fileName":    req.FileName,
			"downloadUrl": baseURL + "/apk/" + url.PathEscape(req.FileName),
			"sha256":      req.SHA256,
			"sizeBytes":   req.SizeBytes,
			"parts":       req.Parts,
		},
	}
	if err := fsPutJSON(ctx, statePrefix+req.Channel+".json", manifest); err != nil {
		writeErr(w, http.StatusBadGateway, "store manifest failed: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "manifest": manifest, "downloadUrl": baseURL + "/apk/" + url.PathEscape(req.FileName)})
}

func handleReleaseMeta(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var payload map[string]any
	if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&payload); err != nil {
		writeErr(w, http.StatusBadRequest, "invalid json")
		return
	}
	channel, _ := payload["channel"].(string)
	if channel != "stable" && channel != "beta" {
		writeErr(w, http.StatusBadRequest, "invalid channel")
		return
	}
	payload["updatedAt"] = time.Now().UnixMilli()
	if err := fsPutJSON(r.Context(), statePrefix+channel+".json", payload); err != nil {
		writeErr(w, http.StatusBadGateway, "store manifest failed: "+err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "manifest": payload})
}

func handleApk(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		writeErr(w, http.StatusMethodNotAllowed, "GET only")
		return
	}
	fileName, err := url.PathUnescape(strings.TrimPrefix(r.URL.Path, "/apk/"))
	if err != nil || !safeName.MatchString(fileName) {
		writeErr(w, http.StatusBadRequest, "invalid file")
		return
	}
	client := function.Files()
	var meta apkMeta
	hasMeta, metaErr := fsGetJSON(r.Context(), metaStatePath(fileName), &meta)
	if metaErr == nil && hasMeta && meta.Parts > 0 {
		if partText := r.URL.Query().Get("part"); partText != "" {
			partIndex, convErr := strconv.Atoi(partText)
			if convErr != nil || partIndex < 0 || partIndex >= meta.Parts {
				writeErr(w, http.StatusBadRequest, "invalid part")
				return
			}
			log.Printf("part %d start get", partIndex)
			partResp, getErr := client.Get(r.Context(), partPath(fileName, partIndex), files.GetOptions{})
			if getErr != nil {
				log.Printf("part %d get failed: %v", partIndex, getErr)
				writeErr(w, http.StatusBadGateway, "part read failed: "+getErr.Error())
				return
			}
			data, readErr := io.ReadAll(partResp.Body)
			_ = partResp.Body.Close()
			log.Printf("part %d read %d err=%v", partIndex, len(data), readErr)
			if readErr != nil {
				writeErr(w, http.StatusBadGateway, "part body failed: "+readErr.Error())
				return
			}
			w.Header().Set("Content-Type", "application/vnd.android.package-archive")
			w.Header().Set("Content-Length", strconv.Itoa(len(data)))
			w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
			if r.Method == http.MethodHead {
				w.WriteHeader(http.StatusOK)
				return
			}
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write(data)
			log.Printf("part %d written", partIndex)
			return
		}
		if r.Method == http.MethodHead {
			w.Header().Set("Content-Type", "application/vnd.android.package-archive")
			w.Header().Set("Content-Length", strconv.FormatInt(meta.SizeBytes, 10))
			w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="%s"`, fileName))
			w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
			w.WriteHeader(http.StatusOK)
			return
		}
		first, err := client.Get(r.Context(), partPath(fileName, 0), files.GetOptions{})
		if err != nil {
			log.Printf("apk %s part 0 get failed: %v", fileName, err)
			writeErr(w, http.StatusBadGateway, "apk part read failed: "+err.Error())
			return
		}
		w.Header().Set("Content-Type", "application/vnd.android.package-archive")
		w.Header().Set("Content-Length", strconv.FormatInt(meta.SizeBytes, 10))
		w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="%s"`, fileName))
		w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
		w.WriteHeader(http.StatusOK)
		_, copyErr := io.Copy(w, first.Body)
		_ = first.Body.Close()
		if copyErr != nil {
			log.Printf("apk %s part 0 copy failed: %v", fileName, copyErr)
			return
		}
		for i := 1; i < meta.Parts; i++ {
			response, err := client.Get(r.Context(), partPath(fileName, i), files.GetOptions{})
			if err != nil {
				log.Printf("apk %s part %d get failed: %v", fileName, i, err)
				return
			}
			_, copyErr := io.Copy(w, response.Body)
			_ = response.Body.Close()
			if copyErr != nil {
				log.Printf("apk %s part %d copy failed: %v", fileName, i, copyErr)
				return
			}
		}
		return
	}
	response, err := client.Get(r.Context(), "apk/"+fileName, files.GetOptions{Range: r.Header.Get("Range")})
	if err != nil {
		// Allow raw single-part uploads (e.g. source bundles uploaded through
		// /release/chunk without a release manifest) to be fetched as a file.
		response, err = client.Get(r.Context(), partPath(fileName, 0), files.GetOptions{Range: r.Header.Get("Range")})
	}
	if err != nil {
		writeErr(w, http.StatusNotFound, "apk not found")
		return
	}
	defer response.Body.Close()
	for _, key := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "ETag"} {
		if value := response.Header.Get(key); value != "" {
			w.Header().Set(key, value)
		}
	}
	w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="%s"`, fileName))
	w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
	w.WriteHeader(response.StatusCode)
	if r.Method == http.MethodHead {
		return
	}
	_, _ = io.Copy(w, response.Body)
}

// ---------------------------------------------------------------------------
// Whale AI backend proxy.
//
// Model names, endpoints and API keys live only in Tiana function parameters
// (environment variables). The app calls /ai/chat and never sees a key.
// Channels with a configured key are tried in AI_PRIMARY / default order, and
// the free anonymous Pollinations channel is always kept as the last fallback.
// ---------------------------------------------------------------------------

type aiMessage struct {
	Role    string `json:"role"`
	Content any    `json:"content"`
}

type aiChannel struct {
	Name    string `json:"name"`
	URL     string `json:"url"`
	Model   string `json:"model"`
	Key     string `json:"-"`
	Timeout int    `json:"timeoutSeconds,omitempty"`
	Free    bool   `json:"free,omitempty"`
	Vision  bool   `json:"vision,omitempty"`
}

// aiContentText extracts the textual portion of either a plain string content
// or an OpenAI-style multimodal content array (text + image_url parts).
func aiContentText(content any) string {
	switch v := content.(type) {
	case string:
		return v
	case []any:
		var b strings.Builder
		for _, raw := range v {
			part, ok := raw.(map[string]any)
			if !ok {
				continue
			}
			if text, ok := part["text"].(string); ok {
				b.WriteString(text)
			}
		}
		return b.String()
	default:
		return ""
	}
}

func aiContentHasImage(content any) bool {
	parts, ok := content.([]any)
	if !ok {
		return false
	}
	for _, raw := range parts {
		part, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		if part["type"] == "image_url" && part["image_url"] != nil {
			return true
		}
	}
	return false
}

func aiContentCountImages(content any) int {
	parts, ok := content.([]any)
	if !ok {
		return 0
	}
	count := 0
	for _, raw := range parts {
		part, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		if part["type"] == "image_url" && part["image_url"] != nil {
			count++
		}
	}
	return count
}

// sanitizeAIContent validates multimodal parts and returns a clean content plus
// its text length. Oversized or malformed image parts are dropped rather than
// failing the whole conversation.
func sanitizeAIContent(content any) (any, int) {
	text, isString := content.(string)
	if isString {
		text = strings.TrimSpace(text)
		if len(text) > 60000 {
			text = text[:60000]
		}
		return text, len(text)
	}
	parts, ok := content.([]any)
	if !ok {
		return "", 0
	}
	cleanParts := make([]any, 0, len(parts)+1)
	total := 0
	images := 0
	for _, raw := range parts {
		part, ok := raw.(map[string]any)
		if !ok {
			continue
		}
		kind, _ := part["type"].(string)
		switch kind {
		case "text":
			text, _ := part["text"].(string)
			text = strings.TrimSpace(text)
			if text == "" {
				continue
			}
			if len(text) > 60000 {
				text = text[:60000]
			}
			total += len(text)
			cleanParts = append(cleanParts, map[string]any{"type": "text", "text": text})
		case "image_url":
			if images >= 6 {
				continue
			}
			img, _ := part["image_url"].(map[string]any)
			url, _ := img["url"].(string)
			url = strings.TrimSpace(url)
			if url == "" || len(url) > 4<<20 {
				continue
			}
			if !strings.HasPrefix(url, "data:image/") && !strings.HasPrefix(url, "http://") && !strings.HasPrefix(url, "https://") {
				continue
			}
			images++
			cleanParts = append(cleanParts, map[string]any{"type": "image_url", "image_url": map[string]any{"url": url}})
		}
	}
	if len(cleanParts) == 0 {
		return "", 0
	}
	return cleanParts, total
}

type aiChatRequest struct {
	Messages []aiMessage `json:"messages"`
	Mode     string      `json:"mode"`
}

func envOr(name, fallback string) string {
	if value := strings.TrimSpace(os.Getenv(name)); value != "" {
		return value
	}
	return fallback
}

func configuredAIChannels() []aiChannel {
	channels := make([]aiChannel, 0, 14)
	add := func(name, keyEnv, modelEnv, defaultModel, defaultURL string, timeout int, vision bool) {
		key := strings.TrimSpace(os.Getenv(keyEnv))
		if key == "" {
			return
		}
		channels = append(channels, aiChannel{
			Name:    name,
			URL:     envOr(modelEnv+"_URL", defaultURL),
			Model:   envOr(modelEnv, defaultModel),
			Key:     key,
			Timeout: timeout,
			Vision:  vision,
		})
	}
	add("DeepSeek", "DEEPSEEK_API_KEY", "DEEPSEEK_MODEL", "deepseek-chat", "https://api.deepseek.com/v1/chat/completions", 35, false)
	add("SiliconFlow", "SILICONFLOW_API_KEY", "SILICONFLOW_MODEL", "Qwen/Qwen2.5-7B-Instruct", "https://api.siliconflow.cn/v1/chat/completions", 35, false)
	add("Zhipu", "ZHIPU_API_KEY", "ZHIPU_MODEL", "glm-4-flash", "https://open.bigmodel.cn/api/paas/v4/chat/completions", 35, true)
	add("OpenRouter", "OPENROUTER_API_KEY", "OPENROUTER_MODEL", "deepseek/deepseek-chat-v3-0324:free", "https://openrouter.ai/api/v1/chat/completions", 40, false)
	add("Moonshot", "MOONSHOT_API_KEY", "MOONSHOT_MODEL", "moonshot-v1-8k", "https://api.moonshot.cn/v1/chat/completions", 35, false)
	add("Gemini", "GEMINI_API_KEY", "GEMINI_MODEL", "gemini-2.0-flash", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", 40, true)
	add("Groq", "GROQ_API_KEY", "GROQ_MODEL", "llama-3.3-70b-versatile", "https://api.groq.com/openai/v1/chat/completions", 35, false)

	// Optional generic slots: AI_CHANNEL_1_KEY / AI_CHANNEL_1_MODEL / AI_CHANNEL_1_URL / AI_CHANNEL_1_NAME
	for i := 1; i <= 3; i++ {
		prefix := "AI_CHANNEL_" + strconv.Itoa(i) + "_"
		if strings.TrimSpace(os.Getenv(prefix+"KEY")) == "" || strings.TrimSpace(os.Getenv(prefix+"URL")) == "" {
			continue
		}
		channels = append(channels, aiChannel{
			Name:    envOr(prefix+"NAME", "Custom"+strconv.Itoa(i)),
			URL:     strings.TrimSpace(os.Getenv(prefix + "URL")),
			Model:   envOr(prefix+"MODEL", "gpt-4o-mini"),
			Key:     strings.TrimSpace(os.Getenv(prefix + "KEY")),
			Timeout: 40,
			Vision:  true,
		})
	}

	// Keyless public/free OpenAI-compatible relays. They are tried after any
	// configured paid/key channels and before Pollinations (which has a strict
	// per-IP limit). URLs/models can still be overridden by environment.
	freeChannels := []struct {
		name, urlEnv, defaultURL, modelEnv, defaultModel string
		timeout                                          int
		vision                                           bool
	}{
		{"Free.ai Vision", "FREEAI_VISION_URL", "https://api.free.ai/v1/chat/completions", "FREEAI_VISION_MODEL", "qwen25-vl", 35, true},
		{"Stonechat FLM", "FLM_URL", "https://flm.stonech.at/v1/chat/completions", "FLM_MODEL", "auto", 22, false},
		{"Free.ai DeepSeek", "FREEAI_DEEPSEEK_URL", "https://api.free.ai/v1/chat/completions", "FREEAI_DEEPSEEK_MODEL", "deepseek-r1", 30, false},
		{"Free.ai Coder", "FREEAI_CODER_URL", "https://api.free.ai/v1/chat/completions", "FREEAI_CODER_MODEL", "qwen3-coder", 30, false},
		{"Free.ai Fast", "FREEAI_FAST_URL", "https://api.free.ai/v1/chat/completions", "FREEAI_FAST_MODEL", "auto-fast", 22, false},
		{"Free.ai", "FREEAI_URL", "https://api.free.ai/v1/chat/completions", "FREEAI_MODEL", "qwen7b", 22, false},
		{"BlockRun", "BLOCKRUN_URL", "https://blockrun.ai/api/v1/chat/completions", "BLOCKRUN_MODEL", "nvidia/nemotron-3.5-lightning", 12, false},
	}
	for _, fc := range freeChannels {
		channels = append(channels, aiChannel{
			Name:    fc.name,
			URL:     envOr(fc.urlEnv, fc.defaultURL),
			Model:   envOr(fc.modelEnv, fc.defaultModel),
			Timeout: fc.timeout,
			Free:    true,
			Vision:  fc.vision,
		})
	}

	pollinationsKey := strings.TrimSpace(os.Getenv("POLLINATIONS_API_KEY"))
	channels = append(channels, aiChannel{
		Name:    "Pollinations",
		URL:     envOr("POLLINATIONS_URL", "https://text.pollinations.ai/openai"),
		Model:   envOr("POLLINATIONS_MODEL", "openai"),
		Key:     pollinationsKey,
		Timeout: 30,
		Free:    pollinationsKey == "",
	})

	// Preferred channel goes first; the rest keep their order.
	primary := strings.ToLower(strings.TrimSpace(os.Getenv("AI_PRIMARY")))
	if primary != "" && primary != "auto" {
		sortAIChannelsByPrimary(channels, primary)
	}
	return channels
}

func sortAIChannelsByPrimary(channels []aiChannel, primary string) {
	for i := range channels {
		if strings.ToLower(channels[i].Name) == primary || strings.Contains(strings.ToLower(channels[i].Name), primary) {
			chosen := channels[i]
			copy(channels[1:i+1], channels[0:i])
			channels[0] = chosen
			return
		}
	}
}

func callAIChannel(ctx context.Context, channel aiChannel, messages []aiMessage) (string, error) {
	body, err := json.Marshal(map[string]any{
		"model":       channel.Model,
		"messages":    messages,
		"temperature": 0.6,
		"stream":      false,
	})
	if err != nil {
		return "", err
	}
	timeout := channel.Timeout
	if timeout <= 0 {
		timeout = 40
	}
	reqCtx, cancel := context.WithTimeout(ctx, time.Duration(timeout)*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(reqCtx, http.MethodPost, channel.URL, bytes.NewReader(body))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
	req.Header.Set("X-Title", "Saltfish Shell Whale AI")
	if channel.Key != "" {
		req.Header.Set("Authorization", "Bearer "+channel.Key)
	}
	resp, err := (&http.Client{Timeout: time.Duration(timeout) * time.Second}).Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
	if err != nil {
		return "", err
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		snippet := strings.TrimSpace(string(raw))
		if len(snippet) > 220 {
			snippet = snippet[:220]
		}
		return "", fmt.Errorf("HTTP %d: %s", resp.StatusCode, snippet)
	}
	var parsed struct {
		Choices []struct {
			Message struct {
				Content string `json:"content"`
			} `json:"message"`
		} `json:"choices"`
		Error struct {
			Message string `json:"message"`
		} `json:"error"`
	}
	if err := json.Unmarshal(raw, &parsed); err != nil {
		return "", fmt.Errorf("invalid response JSON: %v", err)
	}
	if len(parsed.Choices) == 0 {
		if parsed.Error.Message != "" {
			return "", errors.New(parsed.Error.Message)
		}
		return "", errors.New("empty choices")
	}
	content := strings.TrimSpace(parsed.Choices[0].Message.Content)
	if content == "" {
		return "", errors.New("empty content")
	}
	return content, nil
}

func handleAIConfig(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodOptions {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	channels := configuredAIChannels()
	public := make([]map[string]any, 0, len(channels))
	for _, channel := range channels {
		public = append(public, map[string]any{
			"name":       channel.Name,
			"model":      channel.Model,
			"configured": channel.Free || channel.Key != "",
			"free":       channel.Free,
			"vision":     channel.Vision,
		})
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"primary":  envOr("AI_PRIMARY", "auto"),
		"channels": public,
	})
}

// handleAIProbe lets the admin verify each configured channel from the
// function's own egress (some keyless relays block datacenter IPs). Protected
// by the same Function Token as /ai/chat at the gateway.
func handleAIProbe(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodOptions {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	name := strings.TrimSpace(r.URL.Query().Get("provider"))
	if name == "" {
		writeErr(w, http.StatusBadRequest, "provider is required")
		return
	}
	var target *aiChannel
	for _, ch := range configuredAIChannels() {
		if strings.EqualFold(ch.Name, name) {
			c := ch
			target = &c
			break
		}
	}
	if target == nil {
		writeErr(w, http.StatusNotFound, "unknown provider")
		return
	}
	start := time.Now()
	content, err := callAIChannel(r.Context(), *target, []aiMessage{{Role: "user", Content: "只回答数字：2+2等于几？"}})
	elapsed := time.Since(start).Milliseconds()
	if err != nil {
		detail := err.Error()
		if len(detail) > 300 {
			detail = detail[:300]
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "provider": target.Name, "ms": elapsed, "error": detail})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "provider": target.Name, "model": target.Model, "ms": elapsed, "content": content})
}

func handleAIChat(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodOptions {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	// 多模态图片以压缩后的 data URL 随请求发送，放宽到 8MB 以容纳多张图片。
	r.Body = http.MaxBytesReader(w, r.Body, 8<<20)
	var req aiChatRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "invalid JSON body")
		return
	}
	if len(req.Messages) == 0 {
		writeErr(w, http.StatusBadRequest, "messages is required")
		return
	}
	if len(req.Messages) > 32 {
		req.Messages = req.Messages[len(req.Messages)-32:]
	}
	totalChars := 0
	hasVision := false
	clean := make([]aiMessage, 0, len(req.Messages))
	for _, msg := range req.Messages {
		role := strings.ToLower(strings.TrimSpace(msg.Role))
		if role != "system" && role != "user" && role != "assistant" {
			continue
		}
		content, chars := sanitizeAIContent(msg.Content)
		if chars == 0 && !aiContentHasImage(content) {
			continue
		}
		if aiContentHasImage(content) {
			if role != "user" || aiContentCountImages(content) == 0 {
				continue
			}
			hasVision = true
		}
		totalChars += chars
		if totalChars > 160000 {
			writeErr(w, http.StatusRequestEntityTooLarge, "conversation is too long")
			return
		}
		clean = append(clean, aiMessage{Role: role, Content: content})
	}
	if len(clean) == 0 {
		writeErr(w, http.StatusBadRequest, "no valid messages")
		return
	}

	channels := configuredAIChannels()
	if hasVision {
		// 带图片时先走已验证支持 OpenAI 多模态 content 数组的视觉通道，
		// 再回退其余通道，避免纯文本通道无谓报错拖慢回复。
		ordered := make([]aiChannel, 0, len(channels))
		for _, ch := range channels {
			if ch.Vision {
				ordered = append(ordered, ch)
			}
		}
		for _, ch := range channels {
			if !ch.Vision {
				ordered = append(ordered, ch)
			}
		}
		channels = ordered
	}
	attempts := make([]map[string]any, 0, len(channels))
	for _, channel := range channels {
		content, err := callAIChannel(r.Context(), channel, clean)
		if err == nil {
			writeJSON(w, http.StatusOK, map[string]any{
				"ok":       true,
				"content":  content,
				"provider": channel.Name,
				"model":    channel.Model,
				"attempts": attempts,
			})
			return
		}
		detail := err.Error()
		if len(detail) > 260 {
			detail = detail[:260]
		}
		attempts = append(attempts, map[string]any{"provider": channel.Name, "ok": false, "error": detail})
		log.Printf("ai channel %s failed: %s", channel.Name, detail)
	}
	rateLimited := false
	for _, attempt := range attempts {
		if detail, ok := attempt["error"].(string); ok && (strings.Contains(detail, "FREE_LIMIT") || strings.Contains(detail, "402")) {
			rateLimited = true
			break
		}
	}
	if rateLimited {
		writeJSON(w, http.StatusTooManyRequests, map[string]any{
			"ok":       false,
			"error":    "免费 AI 通道限流（约每 45 秒 1 次），请稍后重试；在后台配置 API Key 后可获得更稳定的通道",
			"attempts": attempts,
		})
		return
	}
	writeJSON(w, http.StatusBadGateway, map[string]any{
		"ok":       false,
		"error":    "all AI channels failed",
		"attempts": attempts,
	})
}
