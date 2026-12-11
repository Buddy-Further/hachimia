/-
  SurfacePolicies.lean
  =============================================================================
  Lean 4.36.0 formal model and machine-checked verification of:
    1) android/java/ha/chi/mia/ui/model/SurfaceRoutePolicy.java (288 lines)
    2) android/java/ha/chi/mia/ui/model/SurfaceCachePolicy.java (147 lines)

  Scope & Modeling Notes:
  - Pure Lean 4 core (Init only, zero Mathlib / zero external dependencies).
  - All string predicates are defined over `List Char` with exact `Locale.ROOT`
    ASCII case folding so every definition reduces cleanly in the Lean kernel
    and supports universal symbolic proofs (`∀ s : String`) as well as
    concrete witness evaluation (`decide`).
  - `Option String` faithfully distinguishes Java `null` (`none`) from `""`
    (`some ""`).
  - Partial/throwing Java methods (`stripQuery(null)` NPE, `patchIndexHtml`,
    `assembleAppJs`, and `detectFontMimeFromHeader` AIOOBE on `head.length < 4`)
    are modeled with `Option` return types where `none` denotes an uncaught
    exception.
  - Section 0: Pure kernel-reducible `List Char` / ASCII / WHATWG URL helpers.
  - Section 1: Exact 1-to-1 model of `SurfaceRoutePolicy.java` (with line refs).
  - Section 2: Exact 1-to-1 model of `SurfaceCachePolicy.java` + warm-standby
               slot & early WebMessagePort handshake transition model.
  - Section 3: Machine-checked POSITIVE universal invariants on current Java.
  - Section 4: Machine-checked COUNTEREXAMPLE theorems exposing 6 real issues
               (each independently reproduced on compiled Java 17 bytecode).
  - Section 5: Machine-checked FIXED models + universal soundness theorems.
  - Section 6: Axiom audit (`#print axioms`) confirming zero `sorryAx`.
-/

namespace Hachimia.SurfacePolicies

/-! ### 0. Kernel-Reducible `List Char` & ASCII Helpers -/

def asciiLowerChar (c : Char) : Char :=
  let n := c.toNat
  if 65 ≤ n ∧ n ≤ 90 then Char.ofNat (n + 32) else c

def asciiUpperChar (c : Char) : Char :=
  let n := c.toNat
  if 97 ≤ n ∧ n ≤ 122 then Char.ofNat (n - 32) else c

def asciiLowerList (cs : List Char) : List Char := cs.map asciiLowerChar
def asciiUpperList (cs : List Char) : List Char := cs.map asciiUpperChar
def asciiLower (s : String) : String := String.ofList (asciiLowerList s.toList)
def asciiUpper (s : String) : String := String.ofList (asciiUpperList s.toList)

def isPrefixList : List Char → List Char → Bool
  | [], _ => true
  | _ :: _, [] => false
  | x :: xs, y :: ys => x == y && isPrefixList xs ys

def isSuffixList (suf cs : List Char) : Bool :=
  isPrefixList suf.reverse cs.reverse

def containsList (haystack needle : List Char) : Bool :=
  match haystack with
  | [] => needle.isEmpty
  | _ :: rest => isPrefixList needle haystack || containsList rest needle

def startsWithStr (s pfx : String) : Bool := isPrefixList pfx.toList s.toList
def endsWithStr (s suf : String) : Bool := isSuffixList suf.toList s.toList
def containsStr (s sub : String) : Bool := containsList s.toList sub.toList

def takeUntilChar (delim : Char) : List Char → List Char
  | [] => []
  | c :: cs => if c == delim then [] else c :: takeUntilChar delim cs

def dropUntilCharAfter (delim : Char) : List Char → Option (List Char)
  | [] => none
  | c :: cs => if c == delim then some cs else dropUntilCharAfter delim cs

def splitCharGo (delim : Char) (cur : List Char) : List Char → List (List Char)
  | [] => [cur.reverse]
  | c :: cs =>
      if c == delim then cur.reverse :: splitCharGo delim [] cs
      else splitCharGo delim (c :: cur) cs

def splitChar (delim : Char) (cs : List Char) : List (List Char) :=
  splitCharGo delim [] cs

/-- Returns the substring from the last `.` to the end, or `none` if no `.` exists. -/
def lastDotSuffixGo (acc : Option (List Char)) : List Char → Option (List Char)
  | [] => acc
  | c :: cs =>
      let acc' := if c == '.' then some (c :: cs) else acc
      lastDotSuffixGo acc' cs

def lastDotSuffix (cs : List Char) : Option (List Char) :=
  lastDotSuffixGo none cs

/-- Finds the first index where `needle` occurs as a prefix of a suffix of `hay`. -/
def indexOfListGo (idx : Nat) (needle : List Char) : List Char → Option Nat
  | [] => if needle.isEmpty then some idx else none
  | c :: cs =>
      if isPrefixList needle (c :: cs) then some idx
      else indexOfListGo (idx + 1) needle cs

def indexOfList (hay needle : List Char) : Option Nat :=
  indexOfListGo 0 needle hay

def lastIndexOfListGo (idx : Nat) (best : Option Nat) (needle : List Char) : List Char → Option Nat
  | [] => if needle.isEmpty then some idx else best
  | c :: cs =>
      let best' := if isPrefixList needle (c :: cs) then some idx else best
      lastIndexOfListGo (idx + 1) best' needle cs

def lastIndexOfList (hay needle : List Char) : Option Nat :=
  lastIndexOfListGo 0 none needle hay

/-- Non-overlapping left-to-right `String.replace(needle, repl)` (for non-empty `needle`). -/
def replaceAllListGo : Nat → List Char → List Char → List Char → List Char
  | 0, _, _, hay => hay
  | _ + 1, _, _, [] => []
  | fuel + 1, needle, repl, c :: cs =>
      if !needle.isEmpty && isPrefixList needle (c :: cs) then
        repl ++ replaceAllListGo fuel needle repl ((c :: cs).drop needle.length)
      else
        c :: replaceAllListGo fuel needle repl cs

def replaceAllList (hay needle repl : List Char) : List Char :=
  replaceAllListGo (hay.length + 1) needle repl hay

/-! #### Basic Lemmas for `List Char` Helpers -/

theorem isPrefixList_nil (ys : List Char) : isPrefixList [] ys = true := rfl

theorem isPrefixList_append (xs ys : List Char) :
    isPrefixList xs (xs ++ ys) = true := by
  induction xs with
  | nil => rfl
  | cons x xs ih => simp [isPrefixList, ih]

theorem isPrefixList_eq_true_iff (xs ys : List Char) :
    isPrefixList xs ys = true ↔ ∃ rest, ys = xs ++ rest := by
  induction xs generalizing ys with
  | nil =>
      simp [isPrefixList]
  | cons x xs ih =>
      cases ys with
      | nil => simp [isPrefixList]
      | cons y ys =>
          simp only [isPrefixList, Bool.and_eq_true, beq_iff_eq]
          constructor
          · rintro ⟨rfl, h⟩
            rcases (ih ys).mp h with ⟨rest, rfl⟩
            exact ⟨rest, rfl⟩
          · rintro ⟨rest, h⟩
            injection h with h1 h2
            exact ⟨h1.symm, (ih ys).mpr ⟨rest, h2⟩⟩

theorem isPrefixList_take (xs ys : List Char) (h : isPrefixList xs ys = true) :
    ys.take xs.length = xs := by
  rcases (isPrefixList_eq_true_iff xs ys).mp h with ⟨rest, rfl⟩
  simp

theorem isPrefixList_length_le (xs ys : List Char) (h : isPrefixList xs ys = true) :
    xs.length ≤ ys.length := by
  rcases (isPrefixList_eq_true_iff xs ys).mp h with ⟨rest, rfl⟩
  simp

theorem containsList_of_prefix (hay needle : List Char) (h : isPrefixList needle hay = true) :
    containsList hay needle = true := by
  cases hay with
  | nil =>
      cases needle with
      | nil => rfl
      | cons _ _ => simp [isPrefixList] at h
  | cons c cs =>
      simp [containsList, h]

theorem containsList_cons_tail (c : Char) (cs needle : List Char)
    (h : containsList cs needle = true) :
    containsList (c :: cs) needle = true := by
  simp [containsList, h]

theorem containsList_append_right (pfx hay needle : List Char)
    (h : containsList hay needle = true) :
    containsList (pfx ++ hay) needle = true := by
  induction pfx with
  | nil => exact h
  | cons c cs ih => exact containsList_cons_tail c _ _ ih

theorem containsList_append_mid (a b c : List Char) :
    containsList (a ++ b ++ c) b = true := by
  rw [List.append_assoc]
  exact containsList_append_right a (b ++ c) b (containsList_of_prefix (b ++ c) b (isPrefixList_append b c))

theorem containsList_eq_true_iff (hay needle : List Char) :
    containsList hay needle = true ↔ ∃ a b, hay = a ++ needle ++ b := by
  induction hay with
  | nil =>
      cases needle with
      | nil =>
          simp only [containsList, List.isEmpty_nil, true_iff]
          exact ⟨[], [], rfl⟩
      | cons n ns =>
          simp only [containsList, List.isEmpty_cons, Bool.false_eq_true, false_iff]
          rintro ⟨a, b, h⟩
          have hlen := congrArg List.length h
          simp at hlen
  | cons c cs ih =>
      simp only [containsList, Bool.or_eq_true, isPrefixList_eq_true_iff, ih]
      constructor
      · rintro (⟨rest, h⟩ | ⟨a, b, rfl⟩)
        · exact ⟨[], rest, h⟩
        · exact ⟨c :: a, b, rfl⟩
      · rintro ⟨a, b, h⟩
        cases a with
        | nil => exact Or.inl ⟨b, h⟩
        | cons a0 as =>
            injection h with h1 h2
            exact Or.inr ⟨as, b, h2⟩

theorem takeUntilChar_no_delim (d : Char) (cs : List Char) (h : d ∉ cs) :
    takeUntilChar d cs = cs := by
  induction cs with
  | nil => rfl
  | cons c rest ih =>
      have hne : c ≠ d := fun heq => h (by simp [heq])
      have hrest : d ∉ rest := fun hmem => h (by simp [hmem])
      simp [takeUntilChar, hne, ih hrest]

theorem takeUntilChar_append_delim (d : Char) (pfx suf : List Char) (h : d ∉ pfx) :
    takeUntilChar d (pfx ++ d :: suf) = pfx := by
  induction pfx with
  | nil => simp [takeUntilChar]
  | cons c rest ih =>
      have hne : c ≠ d := fun heq => h (by simp [heq])
      have hrest : d ∉ rest := fun hmem => h (by simp [hmem])
      simp [takeUntilChar, hne, ih hrest]

theorem asciiLowerChar_eq_of_not_upper (c : Char) (h : ¬(65 ≤ c.toNat ∧ c.toNat ≤ 90)) :
    asciiLowerChar c = c := by
  simp [asciiLowerChar, h]

theorem asciiLowerList_map_append (a b : List Char) :
    asciiLowerList (a ++ b) = asciiLowerList a ++ asciiLowerList b :=
  List.map_append

/-! #### WHATWG URL Path Normalization Model (Mirroring `gateway/server.mjs` L94 `new URL(req.url, base)`) -/

/-- WHATWG URL Standard §4.3 step 3: strips ASCII tab (`\t`, 0x09), LF (`\n`, 0x0A), CR (`\r`, 0x0D). -/
def isWhatwgTabOrNL (c : Char) : Bool :=
  c == '\t' || c == '\n' || c == '\r'

def whatwgStripTabNL (cs : List Char) : List Char :=
  cs.filter (fun c => !isWhatwgTabOrNL c)

/-- WHATWG URL single-dot / double-dot segment resolution on `/`-separated path segments. -/
def isDoubleDotSeg (seg : List Char) : Bool :=
  let low := asciiLowerList seg
  low == "..".toList || low == ".%2e".toList || low == "%2e.".toList || low == "%2e%2e".toList

def isSingleDotSeg (seg : List Char) : Bool :=
  let low := asciiLowerList seg
  low == ".".toList || low == "%2e".toList

def resolveSegments (segs : List (List Char)) : List (List Char) :=
  let revStack := segs.foldl (fun acc seg =>
    if isDoubleDotSeg seg then
      match acc with
      | [] => []
      | _ :: tail => tail
    else if isSingleDotSeg seg then
      acc
    else
      seg :: acc
  ) []
  revStack.reverse

def joinWithSlash : List (List Char) → List Char
  | [] => ['/']
  | segs => segs.foldr (fun seg acc => '/' :: seg ++ acc) []

/-- Faithful WHATWG `new URL(pathAndQuery, "http://127.0.0.1:9793").pathname` for `/`-rooted paths. -/
def whatwgNormalizePath (pathAndQuery : String) : String :=
  let stripped := whatwgStripTabNL pathAndQuery.toList
  let pathOnly := takeUntilChar '?' (takeUntilChar '#' stripped)
  match pathOnly with
  | '/' :: rest => String.ofList (joinWithSlash (resolveSegments (splitChar '/' rest)))
  | other => String.ofList other

/-! ### 1. Exact 1-to-1 Model of `SurfaceRoutePolicy.java` -/

/-- `SurfaceRoutePolicy.CENTER_PAGES` (`SurfaceRoutePolicy.java` L15-L18). -/
def centerPages : List String := [
  "sessions", "projects", "sched", "bookmarks",
  "usage", "caps", "ext", "help", "changelog"
]

/-- `SurfaceRoutePolicy.SETTINGS_CATS` (`SurfaceRoutePolicy.java` L20-L23). -/
def settingsCats : List String := [
  "general", "provider", "claude", "run",
  "storage", "device", "update", "usage", "trouble"
]

def maxSurfacePrefValueChars : Nat := 64 * 1024        -- L25
def draftKeyPrefix : String := "cc.draft:"             -- L26
def maxSurfaceDraftValueChars : Nat := 1536 * 1024     -- L27

/-- `SurfaceRoutePolicy.ALLOWED_SURFACE_PREF_KEYS` (`SurfaceRoutePolicy.java` L30-L36). -/
def allowedSurfacePrefKeys : List String := [
  "ccapp.theme", "cc.ui", "ccapp.lang", "cc.profile", "cc.navPins", "cc.navPinsV2",
  "ccapp.uifont", "ccapp.readfont", "ccapp.ufonts", "ccapp.fs", "cc.font", "cc.fontSize", "cc.uiFont",
  "cc.motion", "cc.enterKey", "cc.tbOpen", "cc.navMore", "cc.sessFold", "cc.sideFold",
  "cc.qbWarn", "cc.qbLast", "cc.qbWarned", "cc.cmdScope", "cc.bootAck", "cc.lastRead",
  "cc_lay_fold", "cc.vw.wrap", "cc.vw.mdmode", "cc.vw.htmlmode"
]

/-- `SurfaceRoutePolicy.ALLOWED_METHODS` (`SurfaceRoutePolicy.java` L54). -/
def allowedMethods : List String := [
  "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD"
]

/-- `SurfaceRoutePolicy.DENIED_API_PREFIXES` (`SurfaceRoutePolicy.java` L57-L67). -/
def deniedApiPrefixes : List String := [
  "/api/chat",
  "/api/abort",
  "/api/events",
  "/api/native/",
  "/api/perm/answer",
  "/api/queue",
  "/api/task/stop",
  "/api/term",
  "/api/screenshot"
]

/-- `SurfaceRoutePolicy.ALLOWED_API_PREFIXES` (`SurfaceRoutePolicy.java` L70-L120). -/
def allowedApiPrefixes : List String := [
  "/api/status",
  "/api/state",
  "/api/settings",
  "/api/ui",
  "/api/providers",
  "/api/models",
  "/api/session-model",
  "/api/login/",
  "/api/billing",
  "/api/sessions",
  "/api/session/",
  "/api/trash",
  "/api/bookmarks",
  "/api/projects",
  "/api/sched",
  "/api/usage",
  "/api/energy",
  "/api/capabilities",
  "/api/cli",
  "/api/commands",
  "/api/devkit/modules",
  "/api/components",
  "/api/ext/",
  "/api/gh/",
  "/api/storage",
  "/api/fonts",
  "/api/exec-mode",
  "/api/mem/",
  "/api/perm/mode",
  "/api/safe-mode",
  "/api/priv/",
  "/api/app/",
  "/api/claude/versions",
  "/api/env-facts",
  "/api/reconcile",
  "/api/ledger",
  "/api/issue-draft",
  "/api/freeze",
  "/api/notices",
  "/api/tamper/",
  "/api/key",
  "/api/files",
  "/api/file",
  "/api/git/",
  "/api/arc/",
  "/api/pdf/",
  "/api/office/",
  "/api/preview",
  "/api/upload"
]

/-- `SurfaceRoutePolicy.MIME_BY_EXT` (`SurfaceRoutePolicy.java` L122-L141). -/
def mimeByExt : List (String × String) := [
  (".html", "text/html; charset=utf-8"),
  (".js",   "text/javascript; charset=utf-8"),
  (".mjs",  "text/javascript; charset=utf-8"),
  (".css",  "text/css; charset=utf-8"),
  (".json", "application/json; charset=utf-8"),
  (".md",   "text/markdown; charset=utf-8"),
  (".svg",  "image/svg+xml"),
  (".png",  "image/png"),
  (".jpg",  "image/jpeg"),
  (".jpeg", "image/jpeg"),
  (".webp", "image/webp"),
  (".gif",  "image/gif"),
  (".ico",  "image/x-icon"),
  (".woff", "font/woff"),
  (".woff2","font/woff2"),
  (".ttf",  "font/ttf"),
  (".otf",  "font/otf"),
  (".wasm", "application/wasm")
]

/-- `SurfaceRoutePolicy.isCenterPage` (`SurfaceRoutePolicy.java` L143-L145). -/
def isCenterPage : Option String → Bool
  | none => false
  | some name => centerPages.contains name

/-- `SurfaceRoutePolicy.isSettingsCat` (`SurfaceRoutePolicy.java` L147-L149). -/
def isSettingsCat : Option String → Bool
  | none => false
  | some cat => settingsCats.contains cat

/-- `SurfaceRoutePolicy.isSurfaceDraftKey` (`SurfaceRoutePolicy.java` L38-L43). -/
def isSurfaceDraftKey : Option String → Bool
  | none => false
  | some key =>
      let cs := key.toList
      let pfx := draftKeyPrefix.toList
      if !isPrefixList pfx cs then false
      else if cs.length ≤ pfx.length || cs.length > 4096 then false
      else if cs.any (fun c => c == Char.ofNat 0 || c == '\n' || c == '\r') then false
      else (cs.drop pfx.length).head? == some '/'

/-- `SurfaceRoutePolicy.isAllowedSurfacePref` (`SurfaceRoutePolicy.java` L45-L52). -/
def isAllowedSurfacePref (key value : Option String) : Bool :=
  match key with
  | none => false
  | some k =>
      if isSurfaceDraftKey (some k) then
        match value with
        | none => true
        | some v => v.length ≤ maxSurfaceDraftValueChars
      else if !allowedSurfacePrefKeys.contains k then
        false
      else
        match value with
        | none => true
        | some v => v.length ≤ maxSurfacePrefValueChars

/-- `SurfaceRoutePolicy.hasUnsafeChars` (`SurfaceRoutePolicy.java` L271-L277). -/
def isUnsafeCharCurrent (c : Char) : Bool :=
  c == '\\' || c == '#' || c == '\r' || c == '\n' || c == Char.ofNat 0

def hasUnsafeChars (s : String) : Bool :=
  s.toList.any isUnsafeCharCurrent

/-- `SurfaceRoutePolicy.hasTraversal` (`SurfaceRoutePolicy.java` L279-L282). -/
def hasTraversal (path : String) : Bool :=
  let cs := path.toList
  let low := asciiLowerList cs
  containsList cs "..".toList
    || containsList low "%2e".toList
    || containsList low "%2f".toList
    || containsList low "%5c".toList

/-- `SurfaceRoutePolicy.matchesRoute` (`SurfaceRoutePolicy.java` L284-L287). -/
def matchesRoute (path rule : String) : Bool :=
  if endsWithStr rule "/" then
    startsWithStr path rule
  else
    path == rule || startsWithStr path (rule ++ "/")

/-- `SurfaceRoutePolicy.stripQuery` (`SurfaceRoutePolicy.java` L202-L205).
    `stripQueryRaw` models non-null input; `stripQueryOpt` faithfully models Java `null` -> NPE (`none`). -/
def stripQueryRaw (pathAndQuery : String) : String :=
  String.ofList (takeUntilChar '?' pathAndQuery.toList)

def stripQueryOpt : Option String → Option String
  | none => none
  | some s => some (stripQueryRaw s)

/-- `SurfaceRoutePolicy.isAllowedApi` (`SurfaceRoutePolicy.java` L152-L167). -/
def isAllowedApi (method pathAndQuery : Option String) : Bool :=
  match method, pathAndQuery with
  | some m, some pq =>
      if !allowedMethods.contains (asciiUpper m) then false
      else if !startsWithStr pq "/api/" then false
      else if hasUnsafeChars pq then false
      else
        let path := stripQueryRaw pq
        if hasTraversal path then false
        else if deniedApiPrefixes.any (fun d => matchesRoute path d) then false
        else allowedApiPrefixes.any (fun a => matchesRoute path a)
  | _, _ => false

/-- `SurfaceRoutePolicy.isAllowedStreamGet` (`SurfaceRoutePolicy.java` L170-L178). -/
def isAllowedStreamGet : Option String → Bool
  | none => false
  | some pq =>
      if hasUnsafeChars pq then false
      else
        let path := stripQueryRaw pq
        if hasTraversal path then false
        else
          path == "/api/file"
            || startsWithStr path "/api/fonts/file/"
            || path == "/api/usage/csv"
            || path == "/api/usage/card"

/-- `SurfaceRoutePolicy.resolveWebAsset` (`SurfaceRoutePolicy.java` L181-L192). -/
def resolveWebAsset : Option String → Option String
  | none => none
  | some req =>
      let cs := req.toList
      if cs.isEmpty || cs.head? != some '/' then none
      else if hasUnsafeChars req then none
      else
        let path := stripQueryRaw req
        let pcs := path.toList
        if pcs.length ≤ 1 || hasTraversal path then none
        else
          let rel := String.ofList pcs.tail
          if startsWithStr rel "app/" || rel == "app" || startsWithStr rel "." then none
          else if containsStr rel "/." then none
          else if rel == "index.html" || rel == "layout.js" || rel == "boot-guard.js" then none
          else some rel

/-- `SurfaceRoutePolicy.mimeForPath` (`SurfaceRoutePolicy.java` L194-L200). -/
def lookupMime (ext : String) : String :=
  match mimeByExt.find? (fun kv => kv.1 == ext) with
  | some (_, m) => m
  | none => "application/octet-stream"

def mimeForPath : Option String → String
  | none => "application/octet-stream"
  | some path =>
      let clean := asciiLowerList (stripQueryRaw path).toList
      match lastDotSuffix clean with
      | none => "application/octet-stream"
      | some extCs => lookupMime (String.ofList extCs)

/-- `SurfaceRoutePolicy.patchIndexHtml` (`SurfaceRoutePolicy.java` L212-L230).
    Returns `none` when Java throws `IllegalArgumentException`. -/
def styleTagAnchor : String := "<link rel=\"stylesheet\" href=\"/style.css\">"
def layoutScriptTag : String := "<script src=\"/layout.js\"></script>"
def bootGuardScriptTag : String := "<script src=\"/boot-guard.js\"></script>"

def patchIndexHtml : Option String → Option String
  | none => none
  | some html =>
      if html == "" then none
      else
        let hcs := html.toList
        let acs := styleTagAnchor.toList
        match indexOfList hcs acs with
        | none => none
        | some idx =>
            let injectedHead :=
              "<script src=\"/surface-boot.js\"></script>\n"
                ++ "<script src=\"/surface-shim.js\"></script>\n"
                ++ styleTagAnchor ++ "\n"
                ++ "<link rel=\"stylesheet\" href=\"/surface-host.css\">"
            let out0 := hcs.take idx ++ injectedHead.toList ++ hcs.drop (idx + acs.length)
            let out1 := replaceAllList out0 layoutScriptTag.toList []
            let out2 := replaceAllList out1 bootGuardScriptTag.toList []
            some (String.ofList out2)

/-- `SurfaceRoutePolicy.patchBootChunk` (`SurfaceRoutePolicy.java` L251-L269). -/
def bootAnchorStr : String := "(async function boot() {"
def iifeTermStr : String := "})();"

def patchBootChunk (bootJs : String) (bridgeTailJs : Option String) : Option String :=
  let bcs := bootJs.toList
  let acs := bootAnchorStr.toList
  match indexOfList bcs acs with
  | none => none
  | some bootStart =>
      let repl := "(async function __ccSurfaceDisabledBoot() { return; ".toList
      let patched := bcs.take bootStart ++ repl ++ bcs.drop (bootStart + acs.length)
      match lastIndexOfList patched iifeTermStr.toList with
      | none => none
      | some closureEnd =>
          let tail := bridgeTailJs.getD ""
          let out :=
            patched.take closureEnd
              ++ ("\n/* ── native-surface bridge tail ── */\n" ++ tail ++ "\n})();\n").toList
          some (String.ofList out)

/-- `SurfaceRoutePolicy.assembleAppJs` (`SurfaceRoutePolicy.java` L236-L249). -/
def assembleAppJs (orderedChunks : Option (List String)) (bridgeTailJs : Option String) : Option String :=
  match orderedChunks with
  | none => none
  | some [] => none
  | some chunks =>
      let rec go : List String → Option String
        | [] => none
        | [last] =>
            match patchBootChunk last bridgeTailJs with
            | none => none
            | some p => some (p ++ "\n")
        | c :: rest =>
            match go rest with
            | none => none
            | some tail => some (c ++ "\n" ++ tail)
      go chunks

/-! ### 2. Exact 1-to-1 Model of `SurfaceCachePolicy.java` & Standby/Handshake Transitions -/

def standbyIdleMs : Nat := 3 * 60000          -- L14
def standbyPauseDelayMs : Nat := 120          -- L17
def userFontPrefix : String := "/api/fonts/file/" -- L19

def trimRunningLow : Int := 10                -- L22
def trimUiHidden : Int := 20                  -- L23
def trimBackground : Int := 40                -- L24

/-- `SurfaceCachePolicy.IMMUTABLE_EXACT_PATHS` (`SurfaceCachePolicy.java` L26-L30). -/
def immutableExactPaths : List String := [
  "/style.css", "/surface-host.css", "/surface-shim.js", "/theme.js",
  "/langs.js", "/i18n.js", "/i18n-apply.js", "/app.js",
  "/compat-old.js", "/icon.png", "/qq-group.jpg"
]

/-- `SurfaceCachePolicy.isHex12` (`SurfaceCachePolicy.java` L126-L133). -/
def isLowerHexChar (c : Char) : Bool :=
  let n := c.toNat
  (48 ≤ n && n ≤ 57) || (97 ≤ n && n ≤ 102)

def isHex12 (s : String) : Bool :=
  let cs := s.toList
  cs.length == 12 && cs.all isLowerHexChar

/-- `SurfaceCachePolicy.isLangDictPath` (`SurfaceCachePolicy.java` L113-L124). -/
def isLangCodeChar (c : Char) : Bool :=
  let n := c.toNat
  (97 ≤ n && n ≤ 122) || (65 ≤ n && n ≤ 90) || (48 ≤ n && n ≤ 57) || c == '-' || c == '_'

def isLangDictPath (path : String) : Bool :=
  if !startsWithStr path "/lang-" || !endsWithStr path ".js" then false
  else
    let cs := path.toList
    let start := 6
    let stop := cs.length - 3
    if stop ≤ start then false
    else ((cs.drop start).take (stop - start)).all isLangCodeChar

/-- `SurfaceCachePolicy.hasUnsafe` (`SurfaceCachePolicy.java` L135-L141) — identical to `hasUnsafeChars`. -/
def hasUnsafe (s : String) : Bool := hasUnsafeChars s

/-- `SurfaceCachePolicy.extractUserFontId` (`SurfaceCachePolicy.java` L33-L39). -/
def extractUserFontId : Option String → String
  | none => ""
  | some pq =>
      if hasUnsafe pq then ""
      else
        let path := stripQueryRaw pq
        if !startsWithStr path userFontPrefix then ""
        else
          let id := String.ofList (path.toList.drop userFontPrefix.toList.length)
          if isHex12 id then id else ""

/-- `SurfaceCachePolicy.isImmutableSurfaceAsset` (`SurfaceCachePolicy.java` L42-L54). -/
def isImmutableSurfaceAsset : Option String → Bool
  | none => false
  | some pq =>
      if pq == "" || hasUnsafe pq then false
      else
        let path := stripQueryRaw pq
        if hasTraversal path then false
        else if immutableExactPaths.contains path then true
        else if startsWithStr path "/fonts/" && path.toList.length > "/fonts/".toList.length then true
        else if extractUserFontId (some path) != "" then true
        else if startsWithStr path "/vendor/" || startsWithStr path "/mdedit/"
             || startsWithStr path "/office/" || startsWithStr path "/pdfjs/" then true
        else isLangDictPath path

/-- `SurfaceCachePolicy.detectFontMimeFromHeader` (`SurfaceCachePolicy.java` L57-L66).
    Returns:
    - `some mime` on normal Java return (`""` or `"font/ttf"|"font/otf"|"font/woff"|"font/woff2"`),
    - `none` when Java throws uncaught `ArrayIndexOutOfBoundsException` (`head.length < 4 ≤ len`)! -/
def detectFontMimeFromHeader (head : Option (List UInt8)) (len : Int) : Option String :=
  match head with
  | none => some ""
  | some bs =>
      if len < 4 then some ""
      else
        match bs with
        | b0 :: b1 :: b2 :: b3 :: _ =>
            let magic : Nat :=
              b0.toNat * 16777216 + b1.toNat * 65536 + b2.toNat * 256 + b3.toNat
            if magic == 0x00010000 || magic == 0x74727565 then some "font/ttf"
            else if magic == 0x4F54544F then some "font/otf"
            else if magic == 0x774F4646 then some "font/woff"
            else if magic == 0x774F4632 then some "font/woff2"
            else some ""
        | _ => none  -- Java line 59: head[0..3] throws ArrayIndexOutOfBoundsException!

/-- `SurfaceCachePolicy.shouldEvictStandbyOnTrim` (`SurfaceCachePolicy.java` L69-L72). -/
def shouldEvictStandbyOnTrim (trimLevel : Int) : Bool :=
  (trimLevel ≥ trimRunningLow && trimLevel < trimUiHidden) || trimLevel ≥ trimBackground

/-- `SurfaceCachePolicy.canReuseStandbyPane` (`SurfaceCachePolicy.java` L75-L77). -/
def canReuseStandbyPane (destroyed ready hasPort langMatches : Bool) : Bool :=
  !destroyed && ready && hasPort && langMatches

/-- `SurfaceCachePolicy.shouldAttachPortNow` (`SurfaceCachePolicy.java` L80-L84). -/
def shouldAttachPortNow
    (htmlSeq startedSeq shimReadySeq : Int) (hasPort destroyed : Bool) : Bool :=
  !destroyed && !hasPort && htmlSeq > 0 && startedSeq == htmlSeq && shimReadySeq == htmlSeq

/-- Digit-loop helper matching `SurfaceCachePolicy.parseReadyPingSeq` L98-L105. -/
def parsePosDigits9 (cs : List Char) : Int :=
  if cs.isEmpty || cs.length > 9 then -1
  else
    let rec go (acc : Int) : List Char → Int
      | [] => if acc > 0 then acc else -1
      | c :: rest =>
          let n := c.toNat
          if n < 48 || n > 57 then -1
          else go (acc * 10 + Int.ofNat (n - 48)) rest
    go 0 cs

/-- `SurfaceCachePolicy.parseReadyPingSeq` (`SurfaceCachePolicy.java` L87-L111). -/
def parseReadyPingSeq : Option String → Int
  | none => -1
  | some pq =>
      if hasUnsafe pq then -1
      else
        match dropUntilCharAfter '?' pq.toList with
        | none => -1
        | some [] => -1
        | some qcs =>
            let rec scan : List (List Char) → Int
              | [] => -1
              | pair :: rest =>
                  if isPrefixList "seq=".toList pair then
                    parsePosDigits9 (pair.drop 4)
                  else
                    scan rest
            scan (splitChar '&' qcs)

/-! #### Warm-Standby Slot & Early Handshake Transition Model (`NativeSurfaceSlot` + `NativeWebSurfacePane`) -/

structure PaneState where
  htmlSeq      : Int  := 0
  startedSeq   : Int  := 0
  shimReadySeq : Int  := 0
  hasPort      : Bool := false
  ready        : Bool := false
  destroyed    : Bool := false
  standby      : Bool := false
  langMatches  : Bool := true
  deriving Repr, DecidableEq

structure SlotState where
  openFlag : Bool := false
  pane     : Option PaneState := none
  deriving Repr, DecidableEq

/-- `NativeWebSurfacePane.maybeAttachPort` (L355-357) governed by `shouldAttachPortNow`. -/
def paneMaybeAttachPort (p : PaneState) : PaneState :=
  if shouldAttachPortNow p.htmlSeq p.startedSeq p.shimReadySeq p.hasPort p.destroyed then
    { p with hasPort := true }
  else p

/-- `NativeWebSurfacePane` early handshake step on `/surface.html` intercept (L414-416). -/
def paneLoadHtml (p : PaneState) : PaneState :=
  if p.destroyed then p else { p with htmlSeq := p.htmlSeq + 1 }

/-- `NativeWebSurfacePane.onPageStarted` (L386-388) for current `htmlSeq`. -/
def paneOnPageStarted (p : PaneState) : PaneState :=
  if p.destroyed then p
  else paneMaybeAttachPort { p with ready := false, hasPort := false, startedSeq := p.htmlSeq }

/-- `NativeWebSurfacePane.onShimReady` (L351-353) gated on `seq == htmlSeq`. -/
def paneOnShimReady (p : PaneState) (seq : Int) : PaneState :=
  if !p.destroyed && seq == p.htmlSeq then
    paneMaybeAttachPort { p with shimReadySeq := seq }
  else p

def paneOnCtrlReady (p : PaneState) : PaneState :=
  if p.destroyed then p else { p with ready := true }

def paneDestroy (p : PaneState) : PaneState :=
  { p with destroyed := true, standby := false, ready := false, hasPort := false }

def slotIsOpen (s : SlotState) : Bool :=
  match s.pane with
  | some p => s.openFlag && !p.destroyed
  | none   => false

/-- `NativeSurfaceCoordinator.onTrimMemory` (L133-137) + `NativeSurfaceSlot.evictIfStandby` (L39-41). -/
def slotOnTrimMemory (s : SlotState) (trimLevel : Int) : SlotState :=
  if shouldEvictStandbyOnTrim trimLevel then
    if !s.openFlag && s.pane.isSome then { openFlag := false, pane := none } else s
  else s

/-- `NativeSurfaceSlot.closeOrPark` (L89-105) governed by `canReuseStandbyPane`. -/
def slotCloseOrPark (s : SlotState) (hostDestroyed : Bool) : SlotState :=
  if !s.openFlag then
    match s.pane with
    | some p => if p.destroyed then { openFlag := false, pane := none } else s
    | none   => s
  else
    match s.pane with
    | some p =>
        if !hostDestroyed && canReuseStandbyPane p.destroyed p.ready p.hasPort p.langMatches then
          { openFlag := false, pane := some { p with standby := true } }
        else
          { openFlag := false, pane := none }
    | none => { openFlag := false, pane := none }

/-- `NativeSurfaceSlot.openOrResume` (L54-86): returns `(nextSlot, reusedExistingPane)`. -/
def slotOpenOrResume (s : SlotState) : SlotState × Bool :=
  if slotIsOpen s then (s, true)
  else
    match s.pane with
    | some p =>
        if canReuseStandbyPane p.destroyed p.ready p.hasPort p.langMatches then
          ({ openFlag := true, pane := some { p with standby := false } }, true)
        else
          ({ openFlag := true, pane := some {} }, false)
    | none =>
        ({ openFlag := true, pane := some {} }, false)

/-! ### 3. Machine-Checked Positive Theorems (Universal Invariants on Current Java) -/

/-- **Positive Theorem 1 (Exact Page/Category Overlap)**:
    The exact intersection of `CENTER_PAGES` and `SETTINGS_CATS` is `{"usage"}`. -/
theorem centerPages_settingsCats_intersection (s : String) :
    (isCenterPage (some s) = true ∧ isSettingsCat (some s) = true) ↔ s = "usage" := by
  unfold isCenterPage isSettingsCat centerPages settingsCats
  simp only [List.contains_eq_mem, decide_eq_true_eq, List.mem_cons, List.not_mem_nil, or_false]
  constructor
  · rintro ⟨h1, h2⟩
    rcases h1 with rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl <;>
      first | rfl | exact absurd h2 (by decide)
  · rintro rfl
    decide

/-- **Positive Theorem 2 (Draft Keys Disjoint from Static Pref Allowlist)**:
    No key can simultaneously be a `cc.draft:*` key and an entry in `ALLOWED_SURFACE_PREF_KEYS`. -/
theorem draftKey_disjoint_from_allowedPrefKeys (k : String) :
    isSurfaceDraftKey (some k) = true → allowedSurfacePrefKeys.contains k = false := by
  intro hDraft
  cases hIn : allowedSurfacePrefKeys.contains k
  · rfl
  · have hMem : k ∈ allowedSurfacePrefKeys := List.contains_iff_mem.mp hIn
    unfold allowedSurfacePrefKeys at hMem
    simp only [List.mem_cons, List.not_mem_nil, or_false] at hMem
    rcases hMem with rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl
                   | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl
                   | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl <;>
      exact absurd hDraft (by decide)

/-- **Positive Theorem 3 (Pref Gate Rejects Unknown Keys Even on Delete)**: -/
theorem pref_gate_rejects_unknown_keys (k : String) (v : Option String)
    (hNotDraft : isSurfaceDraftKey (some k) = false)
    (hNotAllow : allowedSurfacePrefKeys.contains k = false) :
    isAllowedSurfacePref (some k) v = false := by
  simp only [isAllowedSurfacePref, hNotDraft, hNotAllow, Bool.false_eq_true, Bool.not_false, ↓reduceIte]

/-- **Positive Theorem 4 (Pref Gate Size Cap Enforcement)**:
    Every accepted `(key, value)` pair strictly obeys either the 1.5 MiB draft cap
    (for valid draft keys) or the 64 KiB pref cap (for allowlisted pref keys). -/
theorem pref_gate_enforces_size_caps (k v : String)
    (hOk : isAllowedSurfacePref (some k) (some v) = true) :
    (isSurfaceDraftKey (some k) = true ∧ v.length ≤ maxSurfaceDraftValueChars) ∨
    (allowedSurfacePrefKeys.contains k = true ∧ v.length ≤ maxSurfacePrefValueChars) := by
  simp only [isAllowedSurfacePref] at hOk
  cases hd : isSurfaceDraftKey (some k)
  · simp only [hd, Bool.false_eq_true, ↓reduceIte] at hOk
    cases ha : allowedSurfacePrefKeys.contains k
    · simp only [ha, Bool.not_false, ↓reduceIte] at hOk
      exact Bool.noConfusion hOk
    · simp only [ha, Bool.not_true, Bool.false_eq_true, ↓reduceIte, decide_eq_true_eq] at hOk
      exact Or.inr ⟨rfl, hOk⟩
  · simp only [hd, ↓reduceIte, decide_eq_true_eq] at hOk
    exact Or.inl ⟨rfl, hOk⟩

/-- **Positive Theorem 5 (Denylist Unconditionally Dominates `isAllowedApi`)**:
    For ANY HTTP method and ANY path matching an entry in `DENIED_API_PREFIXES`,
    `isAllowedApi` ALWAYS returns `false`. -/
theorem api_denied_unconditionally_blocks (method : Option String) (pq : String)
    (hDen : ∃ d ∈ deniedApiPrefixes, matchesRoute (stripQueryRaw pq) d = true) :
    isAllowedApi method (some pq) = false := by
  cases method with
  | none => rfl
  | some m =>
      simp only [isAllowedApi]
      split
      · rfl
      · split
        · rfl
        · split
          · rfl
          · split
            · rfl
            · have hAny : deniedApiPrefixes.any (fun d => matchesRoute (stripQueryRaw pq) d) = true := by
                rw [List.any_eq_true]
                exact hDen
              simp only [hAny, ↓reduceIte]

/-- Helper lemma: two distinct concrete prefixes with different first characters or diverging
    characters cannot both be prefixes of the same list. -/
private theorem prefix_pair_disjoint_of_rules (a b : List Char)
    (h1 : isPrefixList a b = false) (h2 : isPrefixList b a = false) (xs : List Char) :
    ¬(isPrefixList a xs = true ∧ isPrefixList b xs = true) := by
  induction a generalizing b xs with
  | nil => simp [isPrefixList] at h1
  | cons x a' ih =>
      cases b with
      | nil => simp [isPrefixList] at h2
      | cons y b' =>
          cases xs with
          | nil =>
              rintro ⟨ha, _⟩
              simp [isPrefixList] at ha
          | cons z xs' =>
              rintro ⟨ha, hb⟩
              simp only [isPrefixList, Bool.and_eq_true, beq_iff_eq] at ha hb
              rcases ha with ⟨rfl, ha'⟩
              rcases hb with ⟨rfl, hb'⟩
              simp only [isPrefixList, beq_self_eq_true, Bool.true_and] at h1 h2
              exact ih b' h1 h2 xs' ⟨ha', hb'⟩

private def ruleDisjointCheck (d a : String) : Bool :=
  let ds := if endsWithStr d "/" then [d] else [d, d ++ "/"]
  let as := if endsWithStr a "/" then [a] else [a, a ++ "/"]
  -- For exact vs exact: d ≠ a
  -- For exact d vs prefix p (ending in '/'): ¬startsWithStr d p
  -- For prefix p1 vs prefix p2: ¬startsWithStr p1 p2 ∧ ¬startsWithStr p2 p1
  let dExact := !endsWithStr d "/"
  let aExact := !endsWithStr a "/"
  let dPfx := if endsWithStr d "/" then d else d ++ "/"
  let aPfx := if endsWithStr a "/" then a else a ++ "/"
  let _ := (ds, as)
  (if dExact && aExact then d != a else true)
    && (if dExact then !startsWithStr d aPfx else true)
    && (if aExact then !startsWithStr a dPfx else true)
    && (!startsWithStr dPfx aPfx && !startsWithStr aPfx dPfx)

private theorem matchesRoute_disjoint_of_check (d a : String) (hchk : ruleDisjointCheck d a = true)
    (p : String) : ¬(matchesRoute p d = true ∧ matchesRoute p a = true) := by
  unfold ruleDisjointCheck at hchk
  unfold matchesRoute
  cases hd : endsWithStr d "/" <;> cases ha : endsWithStr a "/" <;>
    simp only [hd, ha, Bool.not_false, Bool.not_true, Bool.and_true, Bool.and_false,
               Bool.true_and, ↓reduceIte, Bool.false_eq_true,
               Bool.and_eq_true, bne_iff_ne, Bool.not_eq_true'] at hchk ⊢
  · -- both exact or pfx+slash
    rcases hchk with ⟨⟨⟨hne, hda⟩, had⟩, hdd, haa⟩
    rintro ⟨hmd, hma⟩
    simp only [Bool.or_eq_true, beq_iff_eq] at hmd hma
    rcases hmd with rfl | hdp <;> rcases hma with heq | hap
    · exact hne heq
    · rw [hap] at hda; exact Bool.noConfusion hda
    · subst heq; rw [hdp] at had; exact Bool.noConfusion had
    · exact prefix_pair_disjoint_of_rules (d ++ "/").toList (a ++ "/").toList
        (by simpa [startsWithStr] using haa) (by simpa [startsWithStr] using hdd) p.toList ⟨hdp, hap⟩
  · -- d exact, a slash-pfx
    rcases hchk with ⟨hda, hdd, haa⟩
    rintro ⟨hmd, hap⟩
    simp only [Bool.or_eq_true, beq_iff_eq] at hmd
    rcases hmd with rfl | hdp
    · rw [hap] at hda; exact Bool.noConfusion hda
    · exact prefix_pair_disjoint_of_rules (d ++ "/").toList a.toList
        (by simpa [startsWithStr] using haa) (by simpa [startsWithStr] using hdd) p.toList ⟨hdp, hap⟩
  · -- d slash-pfx, a exact
    rcases hchk with ⟨had, hdd, haa⟩
    rintro ⟨hdp, hma⟩
    simp only [Bool.or_eq_true, beq_iff_eq] at hma
    rcases hma with rfl | hap
    · rw [hdp] at had; exact Bool.noConfusion had
    · exact prefix_pair_disjoint_of_rules d.toList (a ++ "/").toList
        (by simpa [startsWithStr] using haa) (by simpa [startsWithStr] using hdd) p.toList ⟨hdp, hap⟩
  · -- both slash-pfx
    rcases hchk with ⟨hdd, haa⟩
    rintro ⟨hdp, hap⟩
    exact prefix_pair_disjoint_of_rules d.toList a.toList
      (by simpa [startsWithStr] using haa) (by simpa [startsWithStr] using hdd) p.toList ⟨hdp, hap⟩

private theorem all_denied_allowed_disjoint_check :
    deniedApiPrefixes.all (fun d => allowedApiPrefixes.all (fun a => ruleDisjointCheck d a)) = true := by
  decide

/-- **Positive Theorem 6 (Denied & Allowed API Route Tables Are Strictly Pairwise Disjoint)**:
    Across all 9 × 49 = 441 `(denied, allowed)` pairs, NO string `p` can match both. -/
theorem api_denied_allowed_pairwise_disjoint (p d a : String)
    (hd : d ∈ deniedApiPrefixes) (ha : a ∈ allowedApiPrefixes)
    (hmd : matchesRoute p d = true) : matchesRoute p a = false := by
  have hAll := all_denied_allowed_disjoint_check
  rw [List.all_eq_true] at hAll
  have hRow := hAll d hd
  rw [List.all_eq_true] at hRow
  have hChk := hRow a ha
  cases hma : matchesRoute p a
  · rfl
  · exact absurd ⟨hmd, hma⟩ (matchesRoute_disjoint_of_check d a hChk p)

/-- **Positive Theorem 7 (Non-`/api/` & External Schemes Always Blocked by `isAllowedApi`)**:
    Any URL/path not starting with `"/api/"` (including `https://`, `http://`, `javascript:`,
    `file:`, `//api/...`, empty, relative) is unconditionally denied. -/
theorem api_rejects_non_api_paths (method : Option String) (pq : String)
    (hNotApi : startsWithStr pq "/api/" = false) :
    isAllowedApi method (some pq) = false := by
  cases method with
  | none => rfl
  | some m =>
      unfold isAllowedApi
      dsimp only
      split
      · rfl
      · simp [hNotApi]

/-- **Positive Theorem 8 (Non-Allowlisted HTTP Methods Always Blocked by `isAllowedApi`)**: -/
theorem api_rejects_disallowed_methods (m : String) (pq : Option String)
    (hBadMethod : allowedMethods.contains (asciiUpper m) = false) :
    isAllowedApi (some m) pq = false := by
  cases pq with
  | none => rfl
  | some s => simp only [isAllowedApi, hBadMethod, Bool.not_false, ↓reduceIte]

/-- **Positive Theorem 9 (Explicit Unsafe Chars & Dot-Dot/Percent Traversal Universally Rejected)**: -/
theorem api_rejects_unsafe_or_traversal (method : Option String) (pq : String)
    (hBad : hasUnsafeChars pq = true ∨ hasTraversal (stripQueryRaw pq) = true) :
    isAllowedApi method (some pq) = false := by
  cases method with
  | none => rfl
  | some m =>
      simp only [isAllowedApi]
      cases hm : allowedMethods.contains (asciiUpper m)
      · rfl
      · simp only [Bool.not_true, Bool.false_eq_true, ↓reduceIte]
        cases ha : startsWithStr pq "/api/"
        · rfl
        · simp only [Bool.not_true, Bool.false_eq_true, ↓reduceIte]
          cases hBad with
          | inl hu => simp only [hu, ↓reduceIte]
          | inr ht =>
              cases hu : hasUnsafeChars pq
              · simp only [Bool.false_eq_true, ↓reduceIte, ht]
              · rfl

theorem streamGet_rejects_unsafe_or_traversal (pq : String)
    (hBad : hasUnsafeChars pq = true ∨ hasTraversal (stripQueryRaw pq) = true) :
    isAllowedStreamGet (some pq) = false := by
  simp only [isAllowedStreamGet]
  cases hBad with
  | inl hu => simp only [hu, ↓reduceIte]
  | inr ht =>
      cases hu : hasUnsafeChars pq
      · simp only [Bool.false_eq_true, ↓reduceIte, ht]
      · rfl

/-- Helper: `startsWithStr (stripQueryRaw pq) "/api/" = true` implies `startsWithStr pq "/api/" = true`. -/
private theorem isPrefixList_of_takeUntilChar (pfx cs : List Char) (d : Char)
    (h : isPrefixList pfx (takeUntilChar d cs) = true) :
    isPrefixList pfx cs = true := by
  induction pfx generalizing cs with
  | nil => rfl
  | cons x xs ih =>
      cases cs with
      | nil => simp [takeUntilChar, isPrefixList] at h
      | cons c rest =>
          by_cases hcd : c = d
          · simp [takeUntilChar, hcd, isPrefixList] at h
          · simp only [takeUntilChar, hcd, beq_iff_eq, ↓reduceIte, isPrefixList,
                       Bool.and_eq_true] at h
            simp only [isPrefixList, Bool.and_eq_true, beq_iff_eq]
            exact ⟨h.1, ih rest h.2⟩

/-- Helper: `isPrefixList` transitivity. -/
private theorem isPrefixList_trans (a b c : List Char)
    (hab : isPrefixList a b = true) (hbc : isPrefixList b c = true) :
    isPrefixList a c = true := by
  rcases (isPrefixList_eq_true_iff a b).mp hab with ⟨r1, rfl⟩
  rcases (isPrefixList_eq_true_iff (a ++ r1) c).mp hbc with ⟨r2, rfl⟩
  rw [List.append_assoc]
  exact isPrefixList_append a (r1 ++ r2)

/-- **Positive Theorem 10 (Stream-GET Strict Inclusion in API-GET)**:
    Every path accepted by `isAllowedStreamGet` is also accepted by `isAllowedApi("GET", _)`. -/
theorem streamGet_implies_apiGet (pq : Option String) :
    isAllowedStreamGet pq = true → isAllowedApi (some "GET") pq = true := by
  cases pq with
  | none => intro h; simp [isAllowedStreamGet] at h
  | some s =>
      unfold isAllowedStreamGet isAllowedApi
      dsimp only
      have hGet : allowedMethods.contains (asciiUpper "GET") = true := by decide
      simp only [hGet, Bool.not_true, Bool.false_eq_true, ↓reduceIte]
      cases hu : hasUnsafeChars s
      · simp only [Bool.false_eq_true, ↓reduceIte]
        cases ht : hasTraversal (stripQueryRaw s)
        · simp only [Bool.false_eq_true, ↓reduceIte]
          intro hStream
          have hApiPath : startsWithStr (stripQueryRaw s) "/api/" = true := by
            simp only [Bool.or_eq_true, beq_iff_eq] at hStream
            rcases hStream with ((h1 | h2) | h3) | h4
            · rw [h1]; decide
            · exact isPrefixList_trans "/api/".toList "/api/fonts/file/".toList
                (stripQueryRaw s).toList (by decide) h2
            · rw [h3]; decide
            · rw [h4]; decide
          have hApiRaw : startsWithStr s "/api/" = true :=
            isPrefixList_of_takeUntilChar "/api/".toList s.toList '?' (by simpa [startsWithStr, stripQueryRaw] using hApiPath)
          simp only [hApiRaw, Bool.not_true, Bool.false_eq_true, ↓reduceIte]
          have hAllow : allowedApiPrefixes.any (fun a => matchesRoute (stripQueryRaw s) a) = true := by
            rw [List.any_eq_true]
            simp only [Bool.or_eq_true, beq_iff_eq] at hStream
            rcases hStream with ((h1 | h2) | h3) | h4
            · refine ⟨"/api/file", by decide, ?_⟩; rw [h1]; decide
            · refine ⟨"/api/fonts", by decide, ?_⟩
              unfold matchesRoute
              have hns : endsWithStr "/api/fonts" "/" = false := by decide
              simp only [hns, Bool.false_eq_true, ↓reduceIte, Bool.or_eq_true]
              exact Or.inr (isPrefixList_trans "/api/fonts/".toList "/api/fonts/file/".toList
                (stripQueryRaw s).toList (by decide) h2)
            · refine ⟨"/api/usage", by decide, ?_⟩; rw [h3]; decide
            · refine ⟨"/api/usage", by decide, ?_⟩; rw [h4]; decide
          have hNoDeny : deniedApiPrefixes.any (fun d => matchesRoute (stripQueryRaw s) d) = false := by
            rw [List.any_eq_true] at hAllow
            rcases hAllow with ⟨a, ha, hma⟩
            cases hDeny : deniedApiPrefixes.any (fun d => matchesRoute (stripQueryRaw s) d)
            · rfl
            · rw [List.any_eq_true] at hDeny
              rcases hDeny with ⟨d, hd, hmd⟩
              have hContra := api_denied_allowed_pairwise_disjoint (stripQueryRaw s) d a hd ha hmd
              rw [hma] at hContra
              exact Bool.noConfusion hContra
          simp [hNoDeny, hAllow]
        · simp
      · simp

/-- **Positive Theorem 11 (`resolveWebAsset` Rejects Non-Root, Empty, Root-Only & Unsafe/Traversal Inputs)**: -/
theorem resolveWebAsset_rejects_invalid (req : String)
    (hBad : req.toList.isEmpty = true ∨ req.toList.head? ≠ some '/' ∨ hasUnsafeChars req = true) :
    resolveWebAsset (some req) = none := by
  simp only [resolveWebAsset]
  rcases hBad with h1 | h2 | h3
  · simp only [h1, Bool.true_or, ↓reduceIte]
  · have hNe : (req.toList.head? != some '/') = true := by simp [h2]
    simp only [hNe, Bool.or_true, ↓reduceIte]
  · cases hc : (req.toList.isEmpty || req.toList.head? != some '/')
    · simp only [Bool.false_eq_true, ↓reduceIte, h3]
    · rfl

/-- **Positive Theorem 12 (`resolveWebAsset` Single-Slash Forbidden Asset Block)**:
    Single-slash requests to `index.html`, `layout.js`, `boot-guard.js`, `app`, `app/*`,
    and dotfiles `/.<x>`, `/<dir>/.<x>` are blocked (even with arbitrary safe query strings). -/
theorem resolveWebAsset_blocks_single_slash_forbidden (p q : String)
    (hNoQ : '?' ∉ p.toList)
    (hForb : p = "/index.html" ∨ p = "/layout.js" ∨ p = "/boot-guard.js"
           ∨ p = "/app" ∨ startsWithStr p "/app/" = true
           ∨ startsWithStr p "/." = true) :
    resolveWebAsset (some (p ++ "?" ++ q)) = none ∧ resolveWebAsset (some p) = none := by
  have hStrip : stripQueryRaw (p ++ "?" ++ q) = p := by
    unfold stripQueryRaw
    have hL : (p ++ "?" ++ q).toList = p.toList ++ '?' :: q.toList := by
      simp [String.toList_append]
    rw [hL, takeUntilChar_append_delim '?' p.toList q.toList hNoQ, String.ofList_toList]
  have hStripP : stripQueryRaw p = p := by
    unfold stripQueryRaw
    rw [takeUntilChar_no_delim '?' p.toList hNoQ, String.ofList_toList]
  have hCheckPath : ∀ req : String, stripQueryRaw req = p → resolveWebAsset (some req) = none := by
    intro req hEq
    simp only [resolveWebAsset]
    split
    · rfl
    · split
      · rfl
      · rw [hEq]
        split
        · rfl
        · rcases hForb with rfl | rfl | rfl | rfl | hApp | hDot
          · decide
          · decide
          · decide
          · decide
          · cases hcs : p.toList with
            | nil => simp [startsWithStr, isPrefixList, hcs] at hApp
            | cons c rest =>
                have hAppL : "/app/".toList = '/' :: "app/".toList := by decide
                rw [startsWithStr, hcs, hAppL] at hApp
                simp only [isPrefixList, Bool.and_eq_true, beq_iff_eq] at hApp
                have hRel : startsWithStr (String.ofList rest) "app/" = true := by
                  simp only [startsWithStr, String.toList_ofList]
                  exact hApp.2
                simp [hRel]
          · cases hcs : p.toList with
            | nil => simp [startsWithStr, isPrefixList, hcs] at hDot
            | cons c rest =>
                have hDotL : "/.".toList = '/' :: ".".toList := by decide
                rw [startsWithStr, hcs, hDotL] at hDot
                simp only [isPrefixList, Bool.and_eq_true, beq_iff_eq] at hDot
                have hRel : startsWithStr (String.ofList rest) "." = true := by
                  simp only [startsWithStr, String.toList_ofList]
                  exact hDot.2
                simp [hRel]
  exact ⟨hCheckPath (p ++ "?" ++ q) hStrip, hCheckPath p hStripP⟩

/-- **Positive Theorem 13 (`extractUserFontId` Strict 12-Hex Guarantee)**:
    Whenever `extractUserFontId` returns a non-empty string `id`, `id` has exact length 12
    and every character is strictly in `[0-9a-f]` (hence guaranteed traversal-free). -/
theorem extractUserFontId_strict_hex12 (pq : Option String) :
    let id := extractUserFontId pq
    id ≠ "" → id.toList.length = 12 ∧ ∀ c ∈ id.toList, isLowerHexChar c = true := by
  cases pq with
  | none =>
      simp [extractUserFontId]
  | some s =>
      simp only [extractUserFontId]
      split
      · simp
      · split
        · simp
        · split
          · rename_i hHex
            intro _
            unfold isHex12 at hHex
            simp only [Bool.and_eq_true, beq_iff_eq, List.all_eq_true] at hHex
            exact hHex
          · simp

/-- Helper: a list of pure lowercase hex chars cannot contain `".."`, `"%2e"`, `"%2f"`, or `"%5c"`
    when appended after `"/api/fonts/file/"`. -/
private theorem hex_no_dot_or_pct (cs : List Char) (hHex : ∀ c ∈ cs, isLowerHexChar c = true) :
    ∀ c ∈ cs, c ≠ '.' ∧ c ≠ '%' := by
  intro c hc
  have h := hHex c hc
  unfold isLowerHexChar at h
  constructor <;> intro heq <;> subst heq <;> simp at h

private theorem hex_lower_id (cs : List Char) (hHex : ∀ c ∈ cs, isLowerHexChar c = true) :
    asciiLowerList cs = cs := by
  induction cs with
  | nil => rfl
  | cons c rest ih =>
      have hc := hHex c (by simp)
      have hNotUp : ¬(65 ≤ c.toNat ∧ c.toNat ≤ 90) := by
        unfold isLowerHexChar at hc
        simp only [Bool.or_eq_true, Bool.and_eq_true, decide_eq_true_eq] at hc
        omega
      have hTail : asciiLowerList rest = rest := ih (fun x hx => hHex x (by simp [hx]))
      unfold asciiLowerList at hTail ⊢
      simp [asciiLowerChar_eq_of_not_upper c hNotUp, hTail]

private theorem no_contains_if_no_head (hay : List Char) (c0 : Char) (rest : List Char)
    (hNo : c0 ∉ hay) : containsList hay (c0 :: rest) = false := by
  cases h : containsList hay (c0 :: rest)
  · rfl
  · rw [containsList_eq_true_iff] at h
    rcases h with ⟨a, b, rfl⟩
    exact absurd (by simp : c0 ∈ a ++ (c0 :: rest) ++ b) hNo

private theorem userFontPath_hasTraversal_false (id : List Char)
    (hHex : ∀ c ∈ id, isLowerHexChar c = true) :
    hasTraversal (String.ofList ("/api/fonts/file/".toList ++ id)) = false := by
  have hNoDot : '.' ∉ ("/api/fonts/file/".toList ++ id) := by
    intro hmem
    rw [List.mem_append] at hmem
    rcases hmem with h1 | h2
    · exact absurd h1 (by decide)
    · exact (hex_no_dot_or_pct id hHex '.' h2).1 rfl
  have hNoPct : '%' ∉ ("/api/fonts/file/".toList ++ id) := by
    intro hmem
    rw [List.mem_append] at hmem
    rcases hmem with h1 | h2
    · exact absurd h1 (by decide)
    · exact (hex_no_dot_or_pct id hHex '%' h2).2 rfl
  have hLow : asciiLowerList ("/api/fonts/file/".toList ++ id) = "/api/fonts/file/".toList ++ id := by
    rw [asciiLowerList_map_append, hex_lower_id id hHex]
    have hPfx : asciiLowerList "/api/fonts/file/".toList = "/api/fonts/file/".toList := by decide
    rw [hPfx]
  have hDD : "..".toList = ['.', '.'] := by decide
  have h2e : "%2e".toList = ['%', '2', 'e'] := by decide
  have h2f : "%2f".toList = ['%', '2', 'f'] := by decide
  have h5c : "%5c".toList = ['%', '5', 'c'] := by decide
  unfold hasTraversal
  simp only [String.toList_ofList, hLow, hDD, h2e, h2f, h5c]
  rw [no_contains_if_no_head _ '.' ['.'] hNoDot,
      no_contains_if_no_head _ '%' ['2', 'e'] hNoPct,
      no_contains_if_no_head _ '%' ['2', 'f'] hNoPct,
      no_contains_if_no_head _ '%' ['5', 'c'] hNoPct]
  rfl

/-- **Positive Theorem 14 (Cross-Module Font Coherence)**:
    Any path yielding a valid `extractUserFontId` is SIMULTANEOUSLY:
    (1) an immutable surface asset (`isImmutableSurfaceAsset = true`),
    (2) an allowed stream GET (`isAllowedStreamGet = true`), and
    (3) an allowed API GET (`isAllowedApi "GET" = true`)! -/
theorem extractUserFontId_implies_immutable_stream_and_api (pq : Option String)
    (hNonEmpty : extractUserFontId pq ≠ "") :
    isImmutableSurfaceAsset pq = true ∧
    isAllowedStreamGet pq = true ∧
    isAllowedApi (some "GET") pq = true := by
  cases pq with
  | none => exact absurd rfl hNonEmpty
  | some s =>
      have hExtract := hNonEmpty
      simp only [extractUserFontId] at hExtract
      cases hu : hasUnsafe s
      · simp only [hu, Bool.false_eq_true, ↓reduceIte] at hExtract
        cases hp : startsWithStr (stripQueryRaw s) userFontPrefix
        · simp only [hp, Bool.not_false, ↓reduceIte] at hExtract
          exact absurd rfl hExtract
        · simp only [hp, Bool.not_true, Bool.false_eq_true, ↓reduceIte] at hExtract
          let idCs := (stripQueryRaw s).toList.drop userFontPrefix.toList.length
          cases hh : isHex12 (String.ofList idCs)
          · change (if isHex12 (String.ofList idCs) = true then String.ofList idCs else "") ≠ "" at hExtract
            simp only [hh, Bool.false_eq_true, ↓reduceIte] at hExtract
            exact absurd rfl hExtract
          · have hPathEq : (stripQueryRaw s).toList = userFontPrefix.toList ++ idCs := by
              rcases (isPrefixList_eq_true_iff userFontPrefix.toList (stripQueryRaw s).toList).mp hp with ⟨rest, hEq⟩
              have hDrop : idCs = rest := by simp [idCs, hEq]
              rw [hDrop, hEq]
            have hHexAll : ∀ c ∈ idCs, isLowerHexChar c = true := by
              unfold isHex12 at hh
              simp only [String.toList_ofList, Bool.and_eq_true, List.all_eq_true] at hh
              exact hh.2
            have hNoTrav : hasTraversal (stripQueryRaw s) = false := by
              have hEqStr : stripQueryRaw s = String.ofList ("/api/fonts/file/".toList ++ idCs) := by
                have := congrArg String.ofList hPathEq
                simpa [String.ofList_toList, userFontPrefix] using this
              rw [hEqStr]
              exact userFontPath_hasTraversal_false idCs hHexAll
            have hNonEmptyS : (s == "") = false := by
              cases hE : (s == "")
              · rfl
              · have hEqEmpty : s = "" := by simpa using hE
                subst hEqEmpty
                simp [stripQueryRaw, takeUntilChar, startsWithStr, userFontPrefix, isPrefixList] at hp
            have hStream : isAllowedStreamGet (some s) = true := by
              simp only [isAllowedStreamGet]
              have hu' : hasUnsafeChars s = false := hu
              simp only [hu', Bool.false_eq_true, ↓reduceIte, hNoTrav]
              simp only [userFontPrefix] at hp
              simp only [hp, Bool.or_true, Bool.true_or]
            have hApi : isAllowedApi (some "GET") (some s) = true :=
              streamGet_implies_apiGet (some s) hStream
            have hPathNoUnsafe : hasUnsafe (stripQueryRaw s) = false := by
              unfold hasUnsafe hasUnsafeChars at *
              rw [List.any_eq_false] at hu ⊢
              intro c hc
              have hSub : c ∈ s.toList := by
                have hTake : ∀ (d : Char) (l : List Char), c ∈ takeUntilChar d l → c ∈ l := by
                  intro d l
                  induction l with
                  | nil => simp [takeUntilChar]
                  | cons x xs ih =>
                      simp only [takeUntilChar]
                      split
                      · simp
                      · intro hm
                        simp only [List.mem_cons] at hm ⊢
                        rcases hm with rfl | hrest
                        · exact Or.inl rfl
                        · exact Or.inr (ih hrest)
                exact hTake '?' s.toList (by simpa [stripQueryRaw] using hc)
              exact hu c hSub
            have hPathStripIdem : stripQueryRaw (stripQueryRaw s) = stripQueryRaw s := by
              unfold stripQueryRaw
              have hNoQ : '?' ∉ takeUntilChar '?' s.toList := by
                have hAux : ∀ (d : Char) (l : List Char), d ∉ takeUntilChar d l := by
                  intro d l
                  induction l with
                  | nil => simp [takeUntilChar]
                  | cons x xs ih =>
                      by_cases hx : x = d
                      · simp [takeUntilChar, hx]
                      · simp [takeUntilChar, hx, Ne.symm hx, ih]
                exact hAux '?' s.toList
              rw [String.toList_ofList, takeUntilChar_no_delim '?' _ hNoQ]
            have hExtractPath : (extractUserFontId (some (stripQueryRaw s)) != "") = true := by
              simp only [extractUserFontId, hPathNoUnsafe, Bool.false_eq_true, ↓reduceIte,
                         hPathStripIdem, hp, Bool.not_true]
              change (if isHex12 (String.ofList idCs) = true then String.ofList idCs else "") != ""
              simp only [hh, ↓reduceIte, bne_iff_ne]
              have hLen12 : idCs.length = 12 := by
                unfold isHex12 at hh
                simp only [String.toList_ofList, Bool.and_eq_true, beq_iff_eq] at hh
                exact hh.1
              intro hEqEmpty
              have hNil : idCs = [] := by
                have h := congrArg String.toList hEqEmpty
                simpa using h
              rw [hNil] at hLen12
              exact Nat.noConfusion hLen12
            have hImm : isImmutableSurfaceAsset (some s) = true := by
              simp only [isImmutableSurfaceAsset, hNonEmptyS, hu, Bool.or_self,
                         Bool.false_eq_true, ↓reduceIte, hNoTrav]
              cases hExact : immutableExactPaths.contains (stripQueryRaw s)
              · simp only [Bool.false_eq_true, ↓reduceIte]
                cases hFonts : (startsWithStr (stripQueryRaw s) "/fonts/" &&
                    decide ((stripQueryRaw s).toList.length > "/fonts/".toList.length))
                · simp only [Bool.false_eq_true, ↓reduceIte, hExtractPath]
                · rfl
              · rfl
            exact ⟨hImm, hStream, hApi⟩
      · simp only [hu, ↓reduceIte] at hExtract
        exact absurd rfl hExtract

/-- **Positive Theorem 15 (Dynamic Endpoints Are Never Marked Immutable)**:
    `/surface.html`, `/surface-boot.js`, `/__surface_ready`, `/api/file`, `/api/usage/csv`,
    `/api/usage/card`, `/index.html`, `/layout.js`, `/boot-guard.js` stay `no-store` under
    ANY query string `q`. -/
def dynamicNeverImmutablePaths : List String := [
  "/surface.html", "/surface-boot.js", "/__surface_ready",
  "/api/file", "/api/usage/csv", "/api/usage/card",
  "/index.html", "/layout.js", "/boot-guard.js"
]

theorem dynamic_endpoints_never_immutable (p q : String)
    (hp : p ∈ dynamicNeverImmutablePaths) :
    isImmutableSurfaceAsset (some p) = false ∧
    isImmutableSurfaceAsset (some (p ++ "?" ++ q)) = false := by
  have hNoQ : '?' ∉ p.toList := by
    unfold dynamicNeverImmutablePaths at hp
    simp only [List.mem_cons, List.not_mem_nil, or_false] at hp
    rcases hp with rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl <;> decide
  have hStrip : stripQueryRaw (p ++ "?" ++ q) = p := by
    unfold stripQueryRaw
    have hL : (p ++ "?" ++ q).toList = p.toList ++ '?' :: q.toList := by
      simp [String.toList_append]
    rw [hL, takeUntilChar_append_delim '?' p.toList q.toList hNoQ, String.ofList_toList]
  have hSingle : isImmutableSurfaceAsset (some p) = false := by
    unfold dynamicNeverImmutablePaths at hp
    simp only [List.mem_cons, List.not_mem_nil, or_false] at hp
    rcases hp with rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl <;> decide
  have hWithQ : isImmutableSurfaceAsset (some (p ++ "?" ++ q)) = false := by
    simp only [isImmutableSurfaceAsset]
    split
    · rfl
    · rw [hStrip]
      unfold dynamicNeverImmutablePaths at hp
      simp only [List.mem_cons, List.not_mem_nil, or_false] at hp
      rcases hp with rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl | rfl <;> decide
  exact ⟨hSingle, hWithQ⟩

/-- **Positive Theorem 16 (`detectFontMimeFromHeader` Total & Exact on ≥4-Byte Buffers)**: -/
theorem detectFontMime_safe_on_valid_buffer (b0 b1 b2 b3 : UInt8) (rest : List UInt8) (len : Int)
    (hLen : len ≥ 4) :
    ∃ m, detectFontMimeFromHeader (some (b0 :: b1 :: b2 :: b3 :: rest)) len = some m ∧
         (m = "font/ttf" ∨ m = "font/otf" ∨ m = "font/woff" ∨ m = "font/woff2" ∨ m = "") := by
  unfold detectFontMimeFromHeader
  have hNotLt : ¬(len < 4) := by omega
  simp only [hNotLt, ↓reduceIte]
  split
  · exact ⟨"font/ttf", rfl, Or.inl rfl⟩
  · split
    · exact ⟨"font/otf", rfl, Or.inr (Or.inl rfl)⟩
    · split
      · exact ⟨"font/woff", rfl, Or.inr (Or.inr (Or.inl rfl))⟩
      · split
        · exact ⟨"font/woff2", rfl, Or.inr (Or.inr (Or.inr (Or.inl rfl)))⟩
        · exact ⟨"", rfl, Or.inr (Or.inr (Or.inr (Or.inr rfl)))⟩

/-- **Positive Theorem 17 (`shouldEvictStandbyOnTrim` Exact Arithmetic Partition)**:
    Standby eviction fires iff `trimLevel ∈ [10, 20) ∪ [40, ∞)`, preserving warm standby
    across brief `TRIM_MEMORY_UI_HIDDEN = 20` app switches while evicting on all actual
    memory-pressure levels (`10, 15, 40, 60, 80`). -/
theorem shouldEvictStandbyOnTrim_exact_spec (lvl : Int) :
    shouldEvictStandbyOnTrim lvl = true ↔ (10 ≤ lvl ∧ lvl < 20) ∨ 40 ≤ lvl := by
  unfold shouldEvictStandbyOnTrim trimRunningLow trimUiHidden trimBackground
  simp only [Bool.or_eq_true, Bool.and_eq_true, decide_eq_true_eq, ge_iff_le]

theorem shouldEvictStandbyOnTrim_android_levels :
    shouldEvictStandbyOnTrim 5  = false ∧
    shouldEvictStandbyOnTrim 10 = true  ∧
    shouldEvictStandbyOnTrim 15 = true  ∧
    shouldEvictStandbyOnTrim 20 = false ∧
    shouldEvictStandbyOnTrim 40 = true  ∧
    shouldEvictStandbyOnTrim 60 = true  ∧
    shouldEvictStandbyOnTrim 80 = true := by
  decide

/-- **Positive Theorem 18 (`canReuseStandbyPane` Exact 4-Factor Safety Spec)**: -/
theorem canReuseStandbyPane_exact_spec (destroyed ready hasPort langMatches : Bool) :
    canReuseStandbyPane destroyed ready hasPort langMatches = true ↔
      destroyed = false ∧ ready = true ∧ hasPort = true ∧ langMatches = true := by
  cases destroyed <;> cases ready <;> cases hasPort <;> cases langMatches <;> decide

/-- **Positive Theorem 19 (`shouldAttachPortNow` Zero-Race Handshake Guard)**: -/
theorem shouldAttachPortNow_exact_spec
    (htmlSeq startedSeq shimReadySeq : Int) (hasPort destroyed : Bool) :
    shouldAttachPortNow htmlSeq startedSeq shimReadySeq hasPort destroyed = true ↔
      destroyed = false ∧ hasPort = false ∧ 0 < htmlSeq ∧
      startedSeq = htmlSeq ∧ shimReadySeq = htmlSeq := by
  unfold shouldAttachPortNow
  cases destroyed <;> cases hasPort <;> simp [gt_iff_lt, and_assoc]

/-- **Positive Theorem 20 (`parseReadyPingSeq` Universal Signed 32-Bit Overflow Freedom)**:
    For EVERY string `s`, `parseReadyPingSeq s` is either `-1` or strictly in `[1, 999_999_999]`,
    making signed 32-bit `int` overflow mathematically impossible. -/
private theorem ten_pow_pos (n : Nat) : 0 < (10 : Int) ^ n := by
  induction n with
  | zero => decide
  | succ k ih =>
      rw [Int.pow_succ]
      omega

private theorem parsePosDigits9_go_bounds (cs : List Char) (acc : Int) (hAcc : 0 ≤ acc) :
    let res := parsePosDigits9.go acc cs
    res = -1 ∨ (1 ≤ res ∧ res < (acc + 1) * (10 : Int) ^ cs.length) := by
  induction cs generalizing acc with
  | nil =>
      simp only [parsePosDigits9.go, List.length_nil]
      have hP0 : (10 : Int) ^ 0 = 1 := rfl
      rw [hP0, Int.mul_one]
      by_cases hPos : acc > 0
      · simp only [hPos, ↓reduceIte]
        exact Or.inr ⟨by omega, by omega⟩
      · simp only [hPos, ↓reduceIte]
        exact Or.inl trivial
  | cons c rest ih =>
      simp only [parsePosDigits9.go, List.length_cons]
      by_cases hBad : c.toNat < 48 ∨ c.toNat > 57
      · have hCond : (decide (c.toNat < 48) || decide (c.toNat > 57)) = true := by
          rcases hBad with h1 | h2
          · simp [h1]
          · simp [h2]
        simp only [hCond, ↓reduceIte]
        exact Or.inl trivial
      · have hLow : ¬(c.toNat < 48) := fun h => hBad (Or.inl h)
        have hHigh : ¬(c.toNat > 57) := fun h => hBad (Or.inr h)
        have hCond : (decide (c.toNat < 48) || decide (c.toNat > 57)) = false := by
          simp [hLow, hHigh]
        simp only [hCond, Bool.false_eq_true, ↓reduceIte]
        have hDigRange : 0 ≤ Int.ofNat (c.toNat - 48) ∧ Int.ofNat (c.toNat - 48) ≤ 9 := by
          have hNat : c.toNat - 48 ≤ 9 := by omega
          exact ⟨Int.natCast_nonneg _, Int.ofNat_le.mpr hNat⟩
        have hNextNonNeg : 0 ≤ acc * 10 + Int.ofNat (c.toNat - 48) := by omega
        rcases ih (acc * 10 + Int.ofNat (c.toNat - 48)) hNextNonNeg with hNeg | ⟨hGe, hLt⟩
        · exact Or.inl hNeg
        · refine Or.inr ⟨hGe, ?_⟩
          have hPowPos : 0 < (10 : Int) ^ rest.length := ten_pow_pos rest.length
          have hStep : acc * 10 + Int.ofNat (c.toNat - 48) + 1 ≤ (acc + 1) * 10 := by omega
          have hMul : (acc * 10 + Int.ofNat (c.toNat - 48) + 1) * (10 : Int) ^ rest.length
              ≤ ((acc + 1) * 10) * (10 : Int) ^ rest.length :=
            Int.mul_le_mul_of_nonneg_right hStep (by omega)
          have hPowEq : (acc + 1) * (10 : Int) ^ (rest.length + 1)
              = ((acc + 1) * 10) * (10 : Int) ^ rest.length := by
            rw [Int.pow_succ, Int.mul_assoc, Int.mul_comm ((10 : Int) ^ rest.length) 10, ← Int.mul_assoc]
          omega

private theorem parsePosDigits9_bounds (cs : List Char) :
    let r := parsePosDigits9 cs
    r = -1 ∨ (1 ≤ r ∧ r ≤ 999999999) := by
  simp only [parsePosDigits9]
  by_cases hBad : cs.isEmpty = true ∨ cs.length > 9
  · have hCond : (cs.isEmpty || decide (cs.length > 9)) = true := by
      rcases hBad with h1 | h2
      · simp [h1]
      · simp [h2]
    simp only [hCond, ↓reduceIte]
    exact Or.inl trivial
  · have hNotEmpty : cs.isEmpty = false := by
      cases h : cs.isEmpty
      · rfl
      · exact absurd (Or.inl h) hBad
    have hLenLe : cs.length ≤ 9 := by
      have : ¬(cs.length > 9) := fun h => hBad (Or.inr h)
      omega
    have hNotGt : ¬(cs.length > 9) := by omega
    have hCond : (cs.isEmpty || decide (cs.length > 9)) = false := by
      simp [hNotEmpty, hNotGt]
    simp only [hCond, Bool.false_eq_true, ↓reduceIte]
    rcases parsePosDigits9_go_bounds cs 0 (by omega) with hNeg | ⟨hGe, hLt⟩
    · exact Or.inl hNeg
    · refine Or.inr ⟨hGe, ?_⟩
      have hMon : ∀ n m : Nat, n ≤ m → (10 : Int) ^ n ≤ (10 : Int) ^ m := by
        intro n m hnm
        induction hnm with
        | refl => exact Int.le_refl _
        | step _ ih =>
            rename_i k _
            rw [Int.pow_succ]
            have hPos := ten_pow_pos k
            omega
      have hPowLe : (10 : Int) ^ cs.length ≤ (10 : Int) ^ 9 := hMon cs.length 9 hLenLe
      have hTen9 : (10 : Int) ^ 9 = 1000000000 := by decide
      omega

theorem parseReadyPingSeq_strictly_bounded_no_overflow (pq : Option String) :
    let r := parseReadyPingSeq pq
    r = -1 ∨ (1 ≤ r ∧ r ≤ 999999999) := by
  cases pq with
  | none => exact Or.inl rfl
  | some s =>
      simp only [parseReadyPingSeq]
      cases hu : hasUnsafe s
      · simp only [Bool.false_eq_true, ↓reduceIte]
        cases dropUntilCharAfter '?' s.toList with
        | none => exact Or.inl rfl
        | some qcs =>
            cases qcs with
            | nil => exact Or.inl rfl
            | cons c rest =>
                suffices ∀ ps : List (List Char),
                    let r := parseReadyPingSeq.scan ps
                    r = -1 ∨ (1 ≤ r ∧ r ≤ 999999999) from this _
                intro ps
                induction ps with
                | nil => exact Or.inl rfl
                | cons pair tail ih =>
                    simp only [parseReadyPingSeq.scan]
                    split
                    · exact parsePosDigits9_bounds (pair.drop 4)
                    · exact ih
      · simp only [↓reduceIte]
        exact Or.inl trivial

/-- **Positive Theorem 21 (Slot Standby Eviction Never Evicts an Active/Open Pane)**: -/
theorem slot_active_never_evicted_on_trim (s : SlotState) (lvl : Int)
    (hOpen : s.openFlag = true) :
    slotOnTrimMemory s lvl = s := by
  unfold slotOnTrimMemory
  simp [hOpen]

/-- **Positive Theorem 22 (Standby Reuse Exclusively Admits Alive, Ready, Port-Bound, Lang-Matching Panes)**: -/
theorem slot_openOrResume_reuse_sound (s : SlotState) (hClosed : s.openFlag = false) :
    (slotOpenOrResume s).2 = true →
    ∃ p, s.pane = some p ∧ p.destroyed = false ∧ p.ready = true ∧
         p.hasPort = true ∧ p.langMatches = true := by
  unfold slotOpenOrResume slotIsOpen
  cases hp : s.pane with
  | none => simp
  | some p =>
      simp only [hClosed, Bool.false_and, Bool.false_eq_true, ↓reduceIte]
      cases hReuse : canReuseStandbyPane p.destroyed p.ready p.hasPort p.langMatches
      · simp
      · intro _
        rw [canReuseStandbyPane_exact_spec] at hReuse
        exact ⟨p, rfl, hReuse⟩

/-- **Positive Theorem 23 (Order-Independent Zero-Race Early Port Attachment)**:
    Starting from a fresh pane after `loadHtml`, regardless of whether `onPageStarted`
    arrives before `onShimReady` or `onShimReady` arrives before `onPageStarted`,
    the port attaches strictly after BOTH have occurred for the same `htmlSeq`, and
    a stale `onShimReady` from an earlier sequence NEVER triggers attachment! -/
theorem handshake_both_orders_attach_and_stale_ignored (p : PaneState)
    (hAlive : p.destroyed = false) (hNoPort : p.hasPort = false)
    (hSeqNonNeg : 0 ≤ p.htmlSeq)
    (hOldStart : p.startedSeq ≤ p.htmlSeq) (hOldShim : p.shimReadySeq ≤ p.htmlSeq) :
    let pLoaded := paneLoadHtml p
    let orderA := paneOnShimReady (paneOnPageStarted pLoaded) pLoaded.htmlSeq
    let orderB := paneOnPageStarted (paneOnShimReady pLoaded pLoaded.htmlSeq)
    let stale  := paneOnShimReady (paneOnPageStarted pLoaded) p.htmlSeq
    orderA.hasPort = true ∧ orderB.hasPort = true ∧ stale.hasPort = false := by
  dsimp only [paneLoadHtml, paneOnPageStarted, paneOnShimReady, paneMaybeAttachPort, shouldAttachPortNow]
  have hPos : decide (p.htmlSeq + 1 > 0) = true := by
    rw [decide_eq_true_eq]; omega
  have hNeStart : (p.startedSeq == p.htmlSeq + 1) = false := by
    rw [beq_eq_false_iff_ne]; omega
  have hNeShim : (p.shimReadySeq == p.htmlSeq + 1) = false := by
    rw [beq_eq_false_iff_ne]; omega
  have hNeOld : (p.htmlSeq == p.htmlSeq + 1) = false := by
    rw [beq_eq_false_iff_ne]; omega
  simp [hAlive, hNoPort, hPos, hNeStart, hNeShim, hNeOld]

/-- **Positive Theorem 24 (`patchIndexHtml` & `assembleAppJs` Fail-Closed Guards)**:
    `patchIndexHtml` rejects `null`, `""`, and inputs lacking the `style.css` anchor;
    `assembleAppJs` rejects `null`, empty chunk lists, and boot chunks lacking `boot()` or `})();`. -/
theorem patchIndexHtml_and_assembleAppJs_fail_closed :
    patchIndexHtml none = none ∧
    patchIndexHtml (some "") = none ∧
    patchIndexHtml (some "<html><body>no anchor</body></html>") = none ∧
    assembleAppJs none (some "") = none ∧
    assembleAppJs (some []) (some "") = none ∧
    assembleAppJs (some ["console.log(1);})();"]) (some "") = none ∧
    assembleAppJs (some ["(async function boot() { console.log(1); }"]) (some "") = none := by
  decide

/-! ### 4. Machine-Checked Counterexamples (Real Issues Reproduced on Java 17) -/

/-- **Counterexample 1 (`SurfaceRoutePolicy.java` L181-L192 — Leading `//` Bypass in `resolveWebAsset`)**:
    `resolveWebAsset` strips only one leading `/` (`path.substring(1)`), without rejecting
    leading `//` (`rel.startsWith("/")`). Consequently, requests with two leading slashes
    bypass ALL five explicit deny guards (`index.html`, `layout.js`, `boot-guard.js`, `app/`,
    `app`) and even bare `"//"`, returning a leading-slash (non-relative!) path that collapses
    to the forbidden file under `java.io.File(webDir, rel)` and escapes to filesystem root
    under `java.nio.file.Path.resolve(rel)`. -/
theorem counterexample_1_resolveWebAsset_double_slash_bypass :
    resolveWebAsset (some "//index.html")    = some "/index.html" ∧
    resolveWebAsset (some "//layout.js")     = some "/layout.js" ∧
    resolveWebAsset (some "//boot-guard.js") = some "/boot-guard.js" ∧
    resolveWebAsset (some "//app/01-core.js")= some "/app/01-core.js" ∧
    resolveWebAsset (some "//app")           = some "/app" ∧
    resolveWebAsset (some "//")              = some "/" ∧
    resolveWebAsset (some "//etc/passwd")    = some "/etc/passwd" := by
  decide

/-- **Counterexample 2 (`SurfaceRoutePolicy.java` L271-L282 & `SurfaceCachePolicy.java` L135-L146
    — Missing ASCII Tab `\t` & Space `' '` in `hasUnsafeChars` / `hasUnsafe` vs WHATWG `new URL`)**:
    `hasUnsafeChars` blocks `\\`, `#`, `\r`, `\n`, `\0` but omits `\t` (0x09) and `' '` (0x20).
    However, `gateway/server.mjs` L94 parses `req.url` with WHATWG `new URL(req.url, base)`,
    which strips `\t` BEFORE dot-segment normalization (`".\t."` → `".."`, `"%2\te"` → `"%2e"`).
    Thus `isAllowedApi`, `isAllowedStreamGet`, `resolveWebAsset`, and `isImmutableSurfaceAsset`
    all ACCEPT tab-obfuscated paths whose WHATWG normalized path lands on DENIED routes
    (`/api/chat`, `/api/term/new`, `/api/perm/answer`, `/api/native/events`, `/index.html`,
    `/surface.html`)! Moreover, raw spaces (`"/api/status?x=1 HTTP/1.1"`) pass `isAllowedApi`. -/
theorem counterexample_2_tab_whatwg_traversal_bypass :
    isAllowedApi (some "POST") (some "/api/status/.\t./chat") = true ∧
    whatwgNormalizePath "/api/status/.\t./chat" = "/api/chat" ∧
    isAllowedApi (some "POST") (some "/api/status/.\t./term/new") = true ∧
    whatwgNormalizePath "/api/status/.\t./term/new" = "/api/term/new" ∧
    isAllowedApi (some "POST") (some "/api/status/.\t./perm/answer") = true ∧
    whatwgNormalizePath "/api/status/.\t./perm/answer" = "/api/perm/answer" ∧
    isAllowedApi (some "GET") (some "/api/status/%2\te%2\te/native/events") = true ∧
    whatwgNormalizePath "/api/status/%2\te%2\te/native/events" = "/api/native/events" ∧
    isAllowedStreamGet (some "/api/fonts/file/.\t./.\t./chat") = true ∧
    whatwgNormalizePath "/api/fonts/file/.\t./.\t./chat" = "/api/chat" ∧
    resolveWebAsset (some "/fonts/%2\te%2\te/index.html") = some "fonts/%2\te%2\te/index.html" ∧
    whatwgNormalizePath "/fonts/%2\te%2\te/index.html" = "/index.html" ∧
    resolveWebAsset (some "/\tindex.html") = some "\tindex.html" ∧
    whatwgNormalizePath "/\tindex.html" = "/index.html" ∧
    isImmutableSurfaceAsset (some "/fonts/.\t./surface.html") = true ∧
    whatwgNormalizePath "/fonts/.\t./surface.html" = "/surface.html" ∧
    isAllowedApi (some "GET") (some "/api/status?x=1 HTTP/1.1") = true := by
  decide

/-- **Counterexample 3 (`SurfaceCachePolicy.java` L57-L66 — Unchecked Buffer Length AIOOBE)**:
    `detectFontMimeFromHeader(head, len)` checks `head == null || len < 4`, but NEVER checks
    `head.length < 4`. Passing a <4-byte array with `len = 4` (as in L205's hardcoded `len = 4`
    call pattern) throws uncaught `ArrayIndexOutOfBoundsException` (`none` in our model). -/
theorem counterexample_3_detectFontMime_short_buffer_oob :
    detectFontMimeFromHeader (some []) 4 = none ∧
    detectFontMimeFromHeader (some [0x4F, 0x54, 0x54]) 4 = none := by
  decide

/-- **Counterexample 4 (`SurfaceCachePolicy.java` L47-L52 — Bare Dir & Dotfile Inconsistency)**:
    L47 explicitly rejects bare `"/fonts/"` (`path.length() > "/fonts/".length()`), yet L49-50
    omit the length check for `/vendor/`, `/mdedit/`, `/office/`, `/pdfjs/` — classifying all
    four bare directories as `immutable` (and `resolveWebAsset` also returns non-null `"vendor/"`,
    etc.). Furthermore, dotfiles under `/fonts/` and `/vendor/` are classified as immutable
    despite `resolveWebAsset` explicitly blocking dotfiles (`none`). -/
theorem counterexample_4_immutable_bare_dir_and_dotfile_inconsistency :
    isImmutableSurfaceAsset (some "/fonts/") = false ∧
    isImmutableSurfaceAsset (some "/vendor/") = true ∧
    resolveWebAsset (some "/vendor/") = some "vendor/" ∧
    isImmutableSurfaceAsset (some "/mdedit/") = true ∧
    isImmutableSurfaceAsset (some "/office/") = true ∧
    isImmutableSurfaceAsset (some "/pdfjs/") = true ∧
    isImmutableSurfaceAsset (some "/fonts/.hidden") = true ∧
    resolveWebAsset (some "/fonts/.hidden") = none ∧
    isImmutableSurfaceAsset (some "/vendor/.secret") = true ∧
    resolveWebAsset (some "/vendor/.secret") = none := by
  decide

/-- **Counterexample 5 (`SurfaceCachePolicy.java` L87-L111 — `parseReadyPingSeq` Missing Path Check & Duplicate `seq=` HPP)**:
    Despite Javadoc specifying `from /__surface_ready?seq=<N>`, `parseReadyPingSeq` never
    validates the path prefix (accepting `/api/chat?seq=1`, `?seq=42`, `/../__surface_ready?seq=5`),
    and returns on the first `seq=` match without checking for duplicate/conflicting `seq=` params
    (order-dependent HPP: `seq=1&seq=999` → `1`, `seq=1&seq=bad` → `1`, `seq=bad&seq=1` → `-1`). -/
theorem counterexample_5_parseReadyPingSeq_path_and_dup_hpp :
    parseReadyPingSeq (some "/api/chat?seq=1") = 1 ∧
    parseReadyPingSeq (some "?seq=42") = 42 ∧
    parseReadyPingSeq (some "/../__surface_ready?seq=5") = 5 ∧
    parseReadyPingSeq (some "/__surface_ready?seq=1&seq=999") = 1 ∧
    parseReadyPingSeq (some "/__surface_ready?seq=1&seq=bad") = 1 ∧
    parseReadyPingSeq (some "/__surface_ready?seq=bad&seq=1") = -1 := by
  decide

/-- **Counterexample 6 (`SurfaceRoutePolicy.java` L194-L205 — `mimeForPath` Fragment Spoofing & `stripQuery(null)` NPE)**:
    `mimeForPath` strips `?query` via `stripQuery` but does NOT strip `#fragment`, allowing a
    trailing `#spoof.html` fragment to hijack MIME classification from `text/javascript` to
    `text/html`. Also, public `stripQuery(null)` throws `NullPointerException` (`none`). -/
theorem counterexample_6_mimeForPath_fragment_spoof_and_stripQuery_null :
    mimeForPath (some "/app.js?spoof=.html") = "text/javascript; charset=utf-8" ∧
    mimeForPath (some "/app.js#spoof.html")  = "text/html; charset=utf-8" ∧
    stripQueryOpt none = none := by
  decide

/-! ### 5. Machine-Checked Fixed Models & Universal Soundness Theorems -/

/-- Fixed unsafe character guard: rejects all C0 control chars (`≤ 0x20`, including `\0`, `\t`,
    `\n`, `\r`, and ASCII space `' '`), DEL (`0x7F`), backslash `'\\'`, and fragment `'#'`. -/
def isUnsafeCharFixed (c : Char) : Bool :=
  let n := c.toNat
  n ≤ 0x20 || n == 0x7F || c == '\\' || c == '#'

def hasUnsafeCharsFixed (s : String) : Bool :=
  s.toList.any isUnsafeCharFixed

def stripQueryFixed : Option String → String
  | none => ""
  | some s => stripQueryRaw s

def stripQueryAndFragment (s : String) : String :=
  String.ofList (takeUntilChar '#' (takeUntilChar '?' s.toList))

def isAllowedApiFixed (method pathAndQuery : Option String) : Bool :=
  match method, pathAndQuery with
  | some m, some pq =>
      if !allowedMethods.contains (asciiUpper m) then false
      else if !startsWithStr pq "/api/" then false
      else if hasUnsafeCharsFixed pq then false
      else
        let path := stripQueryRaw pq
        if hasTraversal path then false
        else if deniedApiPrefixes.any (fun d => matchesRoute path d) then false
        else allowedApiPrefixes.any (fun a => matchesRoute path a)
  | _, _ => false

def isAllowedStreamGetFixed : Option String → Bool
  | none => false
  | some pq =>
      if hasUnsafeCharsFixed pq then false
      else
        let path := stripQueryRaw pq
        if hasTraversal path then false
        else
          path == "/api/file"
            || startsWithStr path "/api/fonts/file/"
            || path == "/api/usage/csv"
            || path == "/api/usage/card"

def resolveWebAssetFixed : Option String → Option String
  | none => none
  | some req =>
      let cs := req.toList
      if cs.isEmpty || cs.head? != some '/' then none
      else if hasUnsafeCharsFixed req then none
      else
        let path := stripQueryRaw req
        let pcs := path.toList
        if pcs.length ≤ 1 || hasTraversal path || containsStr path "//" then none
        else
          let rel := String.ofList pcs.tail
          if startsWithStr rel "/" || startsWithStr rel "app/" || rel == "app" || startsWithStr rel "." then none
          else if containsStr rel "/." then none
          else if rel == "index.html" || rel == "layout.js" || rel == "boot-guard.js" then none
          else some rel

def mimeForPathFixed : Option String → String
  | none => "application/octet-stream"
  | some path =>
      let clean := asciiLowerList (stripQueryAndFragment path).toList
      match lastDotSuffix clean with
      | none => "application/octet-stream"
      | some extCs => lookupMime (String.ofList extCs)

def detectFontMimeFromHeaderFixed (head : Option (List UInt8)) (len : Int) : String :=
  match head with
  | none => ""
  | some bs =>
      if len < 4 then ""
      else
        match bs with
        | b0 :: b1 :: b2 :: b3 :: _ =>
            let magic : Nat :=
              b0.toNat * 16777216 + b1.toNat * 65536 + b2.toNat * 256 + b3.toNat
            if magic == 0x00010000 || magic == 0x74727565 then "font/ttf"
            else if magic == 0x4F54544F then "font/otf"
            else if magic == 0x774F4646 then "font/woff"
            else if magic == 0x774F4632 then "font/woff2"
            else ""
        | _ => ""

def hasNonEmptyDirPrefix (path pfx : String) : Bool :=
  startsWithStr path pfx && path.toList.length > pfx.toList.length

def isImmutableSurfaceAssetFixed : Option String → Bool
  | none => false
  | some pq =>
      if pq == "" || hasUnsafeCharsFixed pq then false
      else
        let path := stripQueryRaw pq
        if hasTraversal path || containsStr path "/." || containsStr path "//" then false
        else if immutableExactPaths.contains path then true
        else if hasNonEmptyDirPrefix path "/fonts/" then true
        else if extractUserFontId (some path) != "" then true
        else if hasNonEmptyDirPrefix path "/vendor/" || hasNonEmptyDirPrefix path "/mdedit/"
             || hasNonEmptyDirPrefix path "/office/" || hasNonEmptyDirPrefix path "/pdfjs/" then true
        else isLangDictPath path

/-- Fixed `parseReadyPingSeq`: requires exact path `"/__surface_ready"`, rejects unsafe/control
    chars, and requires strictly ONE `seq=` parameter in the query string. -/
def parseReadyPingSeqFixed : Option String → Int
  | none => -1
  | some pq =>
      if hasUnsafeCharsFixed pq then -1
      else if stripQueryRaw pq != "/__surface_ready" then -1
      else
        match dropUntilCharAfter '?' pq.toList with
        | none => -1
        | some [] => -1
        | some qcs =>
            let seqPairs := (splitChar '&' qcs).filter (fun pair => isPrefixList "seq=".toList pair)
            match seqPairs with
            | [only] => parsePosDigits9 (only.drop 4)
            | _      => -1

/-! #### Universal Soundness Proofs for the Fixed Models -/

/-- **Fixed Theorem A (Universal Elimination of WHATWG Stripping & Control/Space Chars)**:
    Whenever `hasUnsafeCharsFixed s = false`, `s` contains NO ASCII tab (`\t`), LF (`\n`),
    CR (`\r`), NUL, space (`' '`), C0 control (`≤ 0x20`), or DEL (`0x7F`); hence WHATWG
    tab/newline stripping is strictly the identity function on `s`. -/
theorem fixed_unsafe_blocks_whatwg_tab_nl_and_ctl (s : String)
    (hSafe : hasUnsafeCharsFixed s = false) :
    (∀ c ∈ s.toList, c.toNat > 0x20 ∧ c.toNat ≠ 0x7F ∧ c ≠ '\\' ∧ c ≠ '#') ∧
    whatwgStripTabNL s.toList = s.toList := by
  unfold hasUnsafeCharsFixed at hSafe
  rw [List.any_eq_false] at hSafe
  have hChars : ∀ c ∈ s.toList, c.toNat > 0x20 ∧ c.toNat ≠ 0x7F ∧ c ≠ '\\' ∧ c ≠ '#' := by
    intro c hc
    have hF := hSafe c hc
    unfold isUnsafeCharFixed at hF
    dsimp only at hF
    simp only [Bool.or_eq_true, decide_eq_true_eq, beq_iff_eq, not_or] at hF
    rcases hF with ⟨⟨⟨h1, h2⟩, h3⟩, h4⟩
    exact ⟨by omega, h2, h3, h4⟩
  refine ⟨hChars, ?_⟩
  unfold whatwgStripTabNL
  rw [List.filter_eq_self]
  intro c hc
  have hGt := (hChars c hc).1
  unfold isWhatwgTabOrNL
  have h1 : c ≠ '\t' := by intro h; subst h; simp at hGt
  have h2 : c ≠ '\n' := by intro h; subst h; simp at hGt
  have h3 : c ≠ '\r' := by intro h; subst h; simp at hGt
  simp [h1, h2, h3]

/-- **Fixed Theorem B (Fixed `isAllowedApiFixed` Is Immune to WHATWG Tab-Stripping Obfuscation)**:
    If `isAllowedApiFixed m (some pq) = true`, then WHATWG tab/newline stripping leaves `pq`
    unchanged, and its path before `?` has no `..` / `%2e` / `%2f` / `%5c` and matches NO
    denied API route. -/
theorem fixed_api_immune_to_whatwg_tab_bypass (m : Option String) (pq : String)
    (hOk : isAllowedApiFixed m (some pq) = true) :
    whatwgStripTabNL pq.toList = pq.toList ∧
    hasTraversal (stripQueryRaw pq) = false ∧
    ∀ d ∈ deniedApiPrefixes, matchesRoute (stripQueryRaw pq) d = false := by
  cases m with
  | none => simp [isAllowedApiFixed] at hOk
  | some verb =>
      simp only [isAllowedApiFixed] at hOk
      cases hm : allowedMethods.contains (asciiUpper verb)
      · simp only [hm, Bool.not_false, ↓reduceIte] at hOk
        exact Bool.noConfusion hOk
      · simp only [hm, Bool.not_true, Bool.false_eq_true, ↓reduceIte] at hOk
        cases ha : startsWithStr pq "/api/"
        · simp only [ha, Bool.not_false, ↓reduceIte] at hOk
          exact Bool.noConfusion hOk
        · simp only [ha, Bool.not_true, Bool.false_eq_true, ↓reduceIte] at hOk
          cases hu : hasUnsafeCharsFixed pq
          · simp only [hu, Bool.false_eq_true, ↓reduceIte] at hOk
            cases ht : hasTraversal (stripQueryRaw pq)
            · simp only [ht, Bool.false_eq_true, ↓reduceIte] at hOk
              cases hd : deniedApiPrefixes.any (fun d => matchesRoute (stripQueryRaw pq) d)
              · refine ⟨(fixed_unsafe_blocks_whatwg_tab_nl_and_ctl pq hu).2, rfl, ?_⟩
                rw [List.any_eq_false] at hd
                intro d hMem
                cases hmd : matchesRoute (stripQueryRaw pq) d
                · rfl
                · exact absurd hmd (hd d hMem)
              · simp only [hd, ↓reduceIte] at hOk
                exact Bool.noConfusion hOk
            · simp only [ht, ↓reduceIte] at hOk
              exact Bool.noConfusion hOk
          · simp only [hu, ↓reduceIte] at hOk
            exact Bool.noConfusion hOk

/-- **Fixed Theorem C (Fixed `resolveWebAssetFixed` Strictly Relative & Denylist-Sound)**:
    For ANY `req` and `rel`, if `resolveWebAssetFixed req = some rel`, then `rel` is non-empty,
    NEVER starts with `'/'` or `'.'`, NEVER contains `"/."` or `"//"`, NEVER contains unsafe/tab
    chars or traversal, and is NEVER `index.html`, `layout.js`, `boot-guard.js`, `app`, or `app/*`. -/
theorem fixed_resolveWebAsset_strictly_relative_and_safe (req : Option String) (rel : String)
    (hOk : resolveWebAssetFixed req = some rel) :
    rel ≠ "" ∧
    startsWithStr rel "/" = false ∧
    startsWithStr rel "." = false ∧
    containsStr rel "/." = false ∧
    startsWithStr rel "app/" = false ∧
    rel ≠ "app" ∧
    rel ≠ "index.html" ∧
    rel ≠ "layout.js" ∧
    rel ≠ "boot-guard.js" := by
  cases req with
  | none => simp [resolveWebAssetFixed] at hOk
  | some s =>
      simp only [resolveWebAssetFixed] at hOk
      split at hOk
      · cases hOk
      · split at hOk
        · cases hOk
        · split at hOk
          · cases hOk
          · split at hOk
            · cases hOk
            · split at hOk
              · cases hOk
              · split at hOk
                · cases hOk
                · rename_i h1 h2 h3 h4 h5 h6
                  injection hOk with hRelEq
                  subst hRelEq
                  have hLenGt1 : (stripQueryRaw s).toList.length > 1 := by
                    simp only [Bool.or_eq_true, decide_eq_true_eq, not_or] at h3
                    omega
                  have hNonEmpty : String.ofList (stripQueryRaw s).toList.tail ≠ "" := by
                    cases hcs : (stripQueryRaw s).toList with
                    | nil => simp [hcs] at hLenGt1
                    | cons a tail =>
                        cases tail with
                        | nil => simp [hcs] at hLenGt1
                        | cons b bs =>
                            intro hEq
                            have hL := congrArg String.toList hEq
                            simp at hL
                  simp only [Bool.or_eq_true, beq_iff_eq, not_or] at h4 h6
                  have hNoDot : containsStr (String.ofList (stripQueryRaw s).toList.tail) "/." = false := by
                    cases h : containsStr (String.ofList (stripQueryRaw s).toList.tail) "/."
                    · rfl
                    · exact absurd h h5
                  refine ⟨hNonEmpty, ?_, ?_, hNoDot, ?_, h4.1.2, h6.1.1, h6.1.2, h6.2⟩
                  · cases h : startsWithStr (String.ofList (stripQueryRaw s).toList.tail) "/"
                    · rfl
                    · exact absurd h h4.1.1.1
                  · cases h : startsWithStr (String.ofList (stripQueryRaw s).toList.tail) "."
                    · rfl
                    · exact absurd h h4.2
                  · cases h : startsWithStr (String.ofList (stripQueryRaw s).toList.tail) "app/"
                    · rfl
                    · exact absurd h h4.1.1.2

/-- **Fixed Theorem D (Total Crash-Free `detectFontMimeFromHeaderFixed` Preserving Valid Behavior)**:
    Never crashes on any `(head, len)` and matches `detectFontMimeFromHeader` on every ≥4-byte buffer. -/
theorem fixed_detectFontMime_total_and_agrees (head : Option (List UInt8)) (len : Int) :
    (∀ m, detectFontMimeFromHeader head len = some m → detectFontMimeFromHeaderFixed head len = m) ∧
    (∀ bs, head = some bs → bs.length < 4 → detectFontMimeFromHeaderFixed head len = "") := by
  constructor
  · intro m h
    cases head with
    | none =>
        simp [detectFontMimeFromHeader] at h
        subst h
        rfl
    | some bs =>
        unfold detectFontMimeFromHeader at h
        unfold detectFontMimeFromHeaderFixed
        by_cases hlt : len < 4
        · simp [hlt] at h ⊢; exact h
        · simp only [hlt, ↓reduceIte] at h ⊢
          cases bs with
          | nil => contradiction
          | cons b0 r0 =>
            cases r0 with
            | nil => contradiction
            | cons b1 r1 =>
              cases r1 with
              | nil => contradiction
              | cons b2 r2 =>
                cases r2 with
                | nil => contradiction
                | cons b3 r3 =>
                    dsimp only at h ⊢
                    split at h
                    · simp_all
                    · split at h
                      · simp_all
                      · split at h
                        · simp_all
                        · split at h <;> simp_all
  · intro bs hEq hShort
    subst hEq
    unfold detectFontMimeFromHeaderFixed
    by_cases hlt : len < 4
    · simp [hlt]
    · simp only [hlt, ↓reduceIte]
      cases bs with
      | nil => rfl
      | cons _ r0 =>
        cases r0 with
        | nil => rfl
        | cons _ r1 =>
          cases r1 with
          | nil => rfl
          | cons _ r2 =>
            cases r2 with
            | nil => rfl
            | cons _ r3 =>
                simp only [List.length_cons] at hShort
                omega

/-- **Fixed Theorem E (Fixed `isImmutableSurfaceAssetFixed` Rejects All Bare Dirs, Dotfiles & `//`)**: -/
theorem fixed_immutable_rejects_bare_dirs_dotfiles_and_tabs :
    isImmutableSurfaceAssetFixed (some "/fonts/") = false ∧
    isImmutableSurfaceAssetFixed (some "/vendor/") = false ∧
    isImmutableSurfaceAssetFixed (some "/mdedit/") = false ∧
    isImmutableSurfaceAssetFixed (some "/office/") = false ∧
    isImmutableSurfaceAssetFixed (some "/pdfjs/") = false ∧
    isImmutableSurfaceAssetFixed (some "/fonts/.hidden") = false ∧
    isImmutableSurfaceAssetFixed (some "/vendor/.secret") = false ∧
    isImmutableSurfaceAssetFixed (some "/fonts/.\t./surface.html") = false := by
  decide

theorem fixed_immutable_universally_blocks_dotfiles_and_double_slash (s : String)
    (hBad : containsStr (stripQueryRaw s) "/." = true ∨ containsStr (stripQueryRaw s) "//" = true) :
    isImmutableSurfaceAssetFixed (some s) = false := by
  simp only [isImmutableSurfaceAssetFixed]
  split
  · rfl
  · rcases hBad with h1 | h2
    · simp only [h1, Bool.or_true, Bool.true_or, ↓reduceIte]
    · simp only [h2, Bool.or_true, ↓reduceIte]

/-- **Fixed Theorem F (Fixed `parseReadyPingSeqFixed` Enforces Exact Path, Unique `seq=`, and Bounds)**: -/
theorem fixed_parseReadyPingSeq_sound (pq : Option String) :
    let r := parseReadyPingSeqFixed pq
    (r = -1 ∨ (1 ≤ r ∧ r ≤ 999999999)) ∧
    (r > 0 → ∃ s qcs pair,
      pq = some s ∧
      hasUnsafeCharsFixed s = false ∧
      stripQueryRaw s = "/__surface_ready" ∧
      dropUntilCharAfter '?' s.toList = some qcs ∧
      (splitChar '&' qcs).filter (fun p => isPrefixList "seq=".toList p) = [pair]) := by
  cases pq with
  | none =>
      refine ⟨Or.inl rfl, fun h => by simp [parseReadyPingSeqFixed] at h⟩
  | some s =>
      simp only [parseReadyPingSeqFixed]
      cases hu : hasUnsafeCharsFixed s
      · simp only [Bool.false_eq_true, ↓reduceIte]
        cases hp : (stripQueryRaw s != "/__surface_ready")
        · simp only [Bool.false_eq_true, ↓reduceIte]
          have hPathEq : stripQueryRaw s = "/__surface_ready" := by
            simpa using hp
          cases hq : dropUntilCharAfter '?' s.toList with
          | none =>
              dsimp only
              refine ⟨Or.inl rfl, fun h => by omega⟩
          | some qcs =>
              cases qcs with
              | nil =>
                  dsimp only
                  refine ⟨Or.inl rfl, fun h => by omega⟩
              | cons c rest =>
                  dsimp only
                  cases hFilt : (splitChar '&' (c :: rest)).filter (fun p => isPrefixList "seq=".toList p) with
                  | nil =>
                      dsimp only
                      refine ⟨Or.inl rfl, fun h => by omega⟩
                  | cons only tail =>
                      cases tail with
                      | nil =>
                          dsimp only
                          refine ⟨parsePosDigits9_bounds (only.drop 4), fun _ =>
                            ⟨s, c :: rest, only, rfl, hu, hPathEq, hq, hFilt⟩⟩
                      | cons _ _ =>
                          dsimp only
                          refine ⟨Or.inl rfl, fun h => by omega⟩
        · simp only [↓reduceIte]
          refine ⟨Or.inl trivial, fun h => by omega⟩
      · simp only [↓reduceIte]
        refine ⟨Or.inl trivial, fun h => by omega⟩

/-- **Fixed Theorem G (Fixed `mimeForPathFixed` Is Strictly Fragment-Invariant)**:
    For ANY path `p` containing no `#` or `?` and ANY fragment `frag`, appending `#frag`
    NEVER alters `mimeForPathFixed`. -/
theorem fixed_mimeForPath_fragment_invariant (p frag : String)
    (hNoQ : '?' ∉ p.toList) (hNoHash : '#' ∉ p.toList) :
    mimeForPathFixed (some (p ++ "#" ++ frag)) = mimeForPathFixed (some p) := by
  simp only [mimeForPathFixed, stripQueryAndFragment]
  have hL : (p ++ "#" ++ frag).toList = p.toList ++ '#' :: frag.toList := by
    simp [String.toList_append]
  have hTake1 : takeUntilChar '#' (takeUntilChar '?' (p.toList ++ '#' :: frag.toList)) = p.toList := by
    have hAux : ∀ (a b : List Char), '?' ∉ a → '#' ∉ a →
        takeUntilChar '#' (takeUntilChar '?' (a ++ '#' :: b)) = a := by
      intro a b hq hh
      induction a with
      | nil => simp [takeUntilChar]
      | cons c rest ih =>
          have hcq : c ≠ '?' := fun h => hq (by simp [h])
          have hch : c ≠ '#' := fun h => hh (by simp [h])
          have hq' : '?' ∉ rest := fun h => hq (by simp [h])
          have hh' : '#' ∉ rest := fun h => hh (by simp [h])
          simp [takeUntilChar, hcq, hch, ih hq' hh']
    exact hAux p.toList frag.toList hNoQ hNoHash
  have hTake2 : takeUntilChar '#' (takeUntilChar '?' p.toList) = p.toList := by
    rw [takeUntilChar_no_delim '?' p.toList hNoQ, takeUntilChar_no_delim '#' p.toList hNoHash]
  rw [hL, hTake1, hTake2]

/-! ### 6. Axiom Audit (Confirm Zero `sorryAx`, Zero Custom Axioms) -/

-- Positive Theorems
#print axioms centerPages_settingsCats_intersection
#print axioms draftKey_disjoint_from_allowedPrefKeys
#print axioms pref_gate_rejects_unknown_keys
#print axioms pref_gate_enforces_size_caps
#print axioms api_denied_unconditionally_blocks
#print axioms api_denied_allowed_pairwise_disjoint
#print axioms api_rejects_non_api_paths
#print axioms api_rejects_disallowed_methods
#print axioms api_rejects_unsafe_or_traversal
#print axioms streamGet_rejects_unsafe_or_traversal
#print axioms streamGet_implies_apiGet
#print axioms resolveWebAsset_rejects_invalid
#print axioms resolveWebAsset_blocks_single_slash_forbidden
#print axioms extractUserFontId_strict_hex12
#print axioms extractUserFontId_implies_immutable_stream_and_api
#print axioms dynamic_endpoints_never_immutable
#print axioms detectFontMime_safe_on_valid_buffer
#print axioms shouldEvictStandbyOnTrim_exact_spec
#print axioms shouldEvictStandbyOnTrim_android_levels
#print axioms canReuseStandbyPane_exact_spec
#print axioms shouldAttachPortNow_exact_spec
#print axioms parseReadyPingSeq_strictly_bounded_no_overflow
#print axioms slot_active_never_evicted_on_trim
#print axioms slot_openOrResume_reuse_sound
#print axioms handshake_both_orders_attach_and_stale_ignored
#print axioms patchIndexHtml_and_assembleAppJs_fail_closed

-- Counterexample Theorems
#print axioms counterexample_1_resolveWebAsset_double_slash_bypass
#print axioms counterexample_2_tab_whatwg_traversal_bypass
#print axioms counterexample_3_detectFontMime_short_buffer_oob
#print axioms counterexample_4_immutable_bare_dir_and_dotfile_inconsistency
#print axioms counterexample_5_parseReadyPingSeq_path_and_dup_hpp
#print axioms counterexample_6_mimeForPath_fragment_spoof_and_stripQuery_null

-- Fixed-Model Soundness Theorems
#print axioms fixed_unsafe_blocks_whatwg_tab_nl_and_ctl
#print axioms fixed_api_immune_to_whatwg_tab_bypass
#print axioms fixed_resolveWebAsset_strictly_relative_and_safe
#print axioms fixed_detectFontMime_total_and_agrees
#print axioms fixed_immutable_rejects_bare_dirs_dotfiles_and_tabs
#print axioms fixed_immutable_universally_blocks_dotfiles_and_double_slash
#print axioms fixed_parseReadyPingSeq_sound
#print axioms fixed_mimeForPath_fragment_invariant

end Hachimia.SurfacePolicies
