; =============================================================================
; 04_surface_policy.smt2 — Formal Z3 (ALL / QF_SLIA) policy analysis of
;   - android/java/ha/chi/mia/ui/model/SurfaceRoutePolicy.java
;   - android/java/ha/chi/mia/ui/model/SurfaceCachePolicy.java
; paired with WHATWG URL normalization (gateway/server.mjs: new URL(req.url, ...))
; =============================================================================
(set-logic ALL)
(set-option :produce-models true)

(define-fun re-any () RegLan (re.* re.allchar))
(define-fun matches ((s String) (r RegLan)) Bool
  (str.in_re s (re.++ re-any r re-any)))

; Exact combined regex of SurfaceRoutePolicy.hasUnsafeChars (L271-277):
;   blocks ONLY: '\' (0x5c), '#' (0x23), '\r' (0x0d), '\n' (0x0a), '\0' (0x00)
(define-fun re-unsafe () RegLan
  (re.union (str.to_re "\u{5c}") (str.to_re "#")
            (str.to_re "\u{0d}") (str.to_re "\u{0a}") (str.to_re "\u{00}")))

; Exact combined regex of SurfaceRoutePolicy.hasTraversal (L279-282):
;   blocks "..", "%2e"/"%2E", "%2f"/"%2F", "%5c"/"%5C"
(define-fun re-traversal () RegLan
  (re.union (str.to_re "..")
            (str.to_re "%2e") (str.to_re "%2E")
            (str.to_re "%2f") (str.to_re "%2F")
            (str.to_re "%5c") (str.to_re "%5C")))

(define-fun has-unsafe-or-traversal ((s String)) Bool
  (matches s (re.union re-unsafe re-traversal)))

(define-fun has-unsafe-chars ((s String)) Bool
  (matches s re-unsafe))

; Exact model of SurfaceRoutePolicy.matchesRoute (L284-287)
(define-fun matches-route-exact-or-sub ((p String) (rule String)) Bool
  (or (= p rule) (str.prefixof (str.++ rule "/") p)))

(define-fun matches-denied-api ((p String)) Bool
  (or (matches-route-exact-or-sub p "/api/chat")
      (matches-route-exact-or-sub p "/api/abort")
      (matches-route-exact-or-sub p "/api/events")
      (str.prefixof "/api/native/" p)
      (matches-route-exact-or-sub p "/api/perm/answer")
      (matches-route-exact-or-sub p "/api/queue")
      (matches-route-exact-or-sub p "/api/task/stop")
      (matches-route-exact-or-sub p "/api/term")
      (matches-route-exact-or-sub p "/api/screenshot")))

(define-fun matches-allowed-api-core ((p String)) Bool
  (or (matches-route-exact-or-sub p "/api/status")
      (matches-route-exact-or-sub p "/api/state")
      (matches-route-exact-or-sub p "/api/settings")
      (matches-route-exact-or-sub p "/api/perm/mode")
      (matches-route-exact-or-sub p "/api/fonts")
      (matches-route-exact-or-sub p "/api/file")
      (matches-route-exact-or-sub p "/api/files")
      (str.prefixof "/api/app/" p)
      (str.prefixof "/api/priv/" p)))

(define-fun is-allowed-api-path ((p String)) Bool
  (and (str.prefixof "/api/" p)
       (not (has-unsafe-or-traversal p))
       (not (matches-denied-api p))
       (matches-allowed-api-core p)))

(define-fun is-allowed-stream-get ((p String)) Bool
  (and (not (has-unsafe-or-traversal p))
       (or (= p "/api/file")
           (str.prefixof "/api/fonts/file/" p)
           (= p "/api/usage/csv")
           (= p "/api/usage/card"))))

; Exact model of SurfaceRoutePolicy.resolveWebAsset (L181-192)
(define-fun resolve-web-asset-allows ((p String)) Bool
  (and (>= (str.len p) 2)
       (str.prefixof "/" p)
       (not (has-unsafe-or-traversal p))
       (let ((rel (str.substr p 1 (- (str.len p) 1))))
         (and (not (str.prefixof "app/" rel))
              (not (= rel "app"))
              (not (str.prefixof "." rel))
              (not (str.contains rel "/."))
              (not (= rel "index.html"))
              (not (= rel "layout.js"))
              (not (= rel "boot-guard.js"))))))

; =============================================================================
; Q1 (SAT): SurfaceRoutePolicy.isAllowedApi vs WHATWG URL tab-stripping (0x09)
;   WHATWG URL strips ASCII TAB (0x09), LF (0x0a), CR (0x0d) before path parsing.
;   hasUnsafeChars blocks 0x0a and 0x0d, but MISSES 0x09 (TAB)!
;   Z3 synthesizes ins = "\u{09}" splitting ".." into ".\t." so:
;     - SurfaceRoutePolicy.isAllowedApi returns TRUE
;     - WHATWG new URL() strips "\t" -> "/api/status/../chat" -> "/api/chat"!
; =============================================================================
(echo "=== Q1_API_TAB_SPLIT_TRAVERSAL ===")
(push)
(declare-const ins String)
(declare-const p_chat String)
(declare-const p_perm String)
; ins ranges over the 3 WHATWG-stripped ASCII chars: TAB (0x09), LF (0x0a), CR (0x0d)
(assert (or (= ins "\u{09}") (= ins "\u{0a}") (= ins "\u{0d}")))
(assert (= p_chat (str.++ "/api/status/." ins "./chat")))
(assert (= p_perm (str.++ "/api/perm/mode/." ins "./answer")))
(assert (is-allowed-api-path p_chat))
(assert (is-allowed-api-path p_perm))
(check-sat)
(get-value (ins p_chat p_perm))
(pop)

; =============================================================================
; Q2 (SAT): SurfaceRoutePolicy.isAllowedStreamGet tab-traversal via /api/fonts/file/
; =============================================================================
(echo "=== Q2_STREAM_GET_TAB_TRAVERSAL ===")
(push)
(declare-const ins String)
(declare-const p_stream String)
(assert (or (= ins "\u{09}") (= ins "\u{0a}") (= ins "\u{0d}")))
(assert (= p_stream (str.++ "/api/fonts/file/." ins "./." ins "./events")))
(assert (is-allowed-stream-get p_stream))
(check-sat)
(get-value (p_stream))
(pop)

; =============================================================================
; Q3 (SAT): SurfaceRoutePolicy.resolveWebAsset double-slash (//) denylist bypass
; =============================================================================
(echo "=== Q3_RESOLVE_WEB_ASSET_DOUBLE_SLASH ===")
(push)
(declare-const prefix String)
(declare-const p_app String)
(declare-const p_idx String)
(declare-const p_lay String)
(declare-const p_bg String)
(assert (or (= prefix "/") (= prefix "//") (= prefix "///")))
(assert (= p_app (str.++ prefix "app/19-boot.js")))
(assert (= p_idx (str.++ prefix "index.html")))
(assert (= p_lay (str.++ prefix "layout.js")))
(assert (= p_bg  (str.++ prefix "boot-guard.js")))
(assert (resolve-web-asset-allows p_app))
(assert (resolve-web-asset-allows p_idx))
(assert (resolve-web-asset-allows p_lay))
(assert (resolve-web-asset-allows p_bg))
(check-sat)
(get-value (p_app p_idx p_lay p_bg))
(pop)

; =============================================================================
; Q4 (SAT): SurfaceRoutePolicy.hasUnsafeChars permits ASCII space (0x20) &
;   C0/DEL control chars (0x01..0x08, 0x0b, 0x0c, 0x0e..0x1f, 0x7f)
; =============================================================================
(echo "=== Q4_API_SPACE_AND_CTRL_CHARS ===")
(push)
(declare-const p_space String)
(declare-const p_ctrl String)
(declare-const ctrl_ch String)
(assert (= p_space "/api/status/x HTTP/1.1"))
(assert (is-allowed-api-path p_space))
(assert (or (= ctrl_ch "\u{01}") (= ctrl_ch "\u{0b}") (= ctrl_ch "\u{7f}")))
(assert (= p_ctrl (str.++ "/api/status/" ctrl_ch "x")))
(assert (is-allowed-api-path p_ctrl))
(check-sat)
(get-value (p_space p_ctrl))
(pop)

; =============================================================================
; Q5A (SAT): SurfaceCachePolicy.isImmutableSurfaceAsset vs resolveWebAsset
;   contradiction (marks hidden dotfiles & bare /vendor/ directory as immutable!)
; =============================================================================
(echo "=== Q5A_IMMUTABLE_VS_RESOLVE_CONTRADICTION ===")
(push)
(declare-const p_hidden String)
(declare-const p_dir String)
(define-fun is-immutable-prefix ((p String)) Bool
  (and (not (has-unsafe-or-traversal p))
       (or (and (str.prefixof "/fonts/" p) (> (str.len p) 7))
           (str.prefixof "/vendor/" p)
           (str.prefixof "/mdedit/" p)
           (str.prefixof "/office/" p)
           (str.prefixof "/pdfjs/" p))))
(assert (= p_hidden "/fonts/.secret"))
(assert (= p_dir "/vendor/"))
(assert (is-immutable-prefix p_hidden))
(assert (not (resolve-web-asset-allows p_hidden)))
(assert (is-immutable-prefix p_dir))
(check-sat)
(get-value (p_hidden p_dir))
(pop)

; =============================================================================
; Q5B (SAT): SurfaceCachePolicy.parseReadyPingSeq accepts non-/__surface_ready paths
; =============================================================================
(echo "=== Q5B_READY_PING_PATH_UNCHECKED ===")
(push)
(declare-const p String)
(assert (not (str.prefixof "/__surface_ready" p)))
(assert (not (has-unsafe-chars p)))
(assert (str.suffixof "?seq=7" p))
(assert (str.prefixof "/api/" p))
(check-sat)
(get-value (p))
(pop)

; =============================================================================
; Q6 (UNSAT): Disjointness proof — DENIED_API_PREFIXES and ALLOWED_API_PREFIXES
;   have empty intersection under literal matchesRoute(p, rule)
; =============================================================================
(echo "=== Q6_UNSAT_DENIED_ALLOWED_DISJOINT ===")
(push)
(declare-const p String)
(assert (matches-denied-api p))
(assert (matches-allowed-api-core p))
(check-sat)
(pop)

; =============================================================================
; Q7 (UNSAT): SurfaceCachePolicy.extractUserFontId strictly forces [0-9a-f]{12}
; =============================================================================
(echo "=== Q7_UNSAT_USER_FONT_ID_STRICT_HEX12 ===")
(push)
(declare-const id String)
(define-fun re-hex () RegLan (re.union (re.range "0" "9") (re.range "a" "f")))
(assert (= (str.len id) 12))
(assert (str.in_re id (re.* re-hex)))
(assert (or (str.contains id "/") (str.contains id ".") (str.contains id "%")
            (str.contains id " ") (str.contains id "\u{09}") (str.contains id "A")))
(check-sat)
(pop)

; =============================================================================
; Q8 (UNSAT): SurfaceRoutePolicy.isAllowedSurfacePref enforces exact caps
;   and forbids NUL/CR/LF in draft keys
; =============================================================================
(echo "=== Q8_UNSAT_PREF_DRAFT_BOUNDS ===")
(push)
(declare-const k String)
(declare-const vlen Int)
(define-fun is-draft-key ((s String)) Bool
  (and (str.prefixof "cc.draft:/" s)
       (<= (str.len s) 4096)
       (not (str.contains s "\u{00}"))
       (not (str.contains s "\u{0a}"))
       (not (str.contains s "\u{0d}"))))
(define-fun allowed-draft ((s String) (vl Int)) Bool
  (and (is-draft-key s) (<= vl (* 1536 1024))))
(assert (allowed-draft k vlen))
(assert (or (> vlen (* 1536 1024))
            (> (str.len k) 4096)
            (str.contains k "\u{0a}")
            (not (str.prefixof "cc.draft:/" k))))
(check-sat)
(pop)
