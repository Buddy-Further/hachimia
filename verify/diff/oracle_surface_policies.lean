import SurfacePolicies

open Hachimia.SurfacePolicies

def hexVal (c : Char) : Nat :=
  if '0' ≤ c && c ≤ '9' then c.toNat - '0'.toNat
  else if 'a' ≤ c && c ≤ 'f' then c.toNat - 'a'.toNat + 10
  else if 'A' ≤ c && c ≤ 'F' then c.toNat - 'A'.toNat + 10
  else 0

def unescGo (inEsc : Bool) (hexAcc : Nat) (out : List Char) : List Char → List Char
  | [] => out.reverse
  | c :: rest =>
      if inEsc then
        if c == ';' then unescGo false 0 (Char.ofNat hexAcc :: out) rest
        else unescGo true (hexAcc * 16 + hexVal c) out rest
      else if c == '%' then
        unescGo true 0 out rest
      else
        unescGo false 0 (c :: out) rest

def unesc (s : String) : String :=
  String.ofList (unescGo false 0 [] s.toList)

def escChar (c : Char) : String :=
  let n := c.toNat
  if c == '%' || n < 32 || n >= 127 then
    "%" ++ String.ofList (Nat.toDigits 16 n) ++ ";"
  else
    String.singleton c

def esc (s : String) : String :=
  String.join (s.toList.map escChar)

/-- Supports NULL, R:<count>:<esc_unit> for fast large-string tests, or plain escaped string. -/
def parseOptStr (s : String) : Option String :=
  if s == "NULL" then none
  else
    match s.splitOn ":" with
    | "REP" :: nStr :: rest =>
        let n := (nStr.toNat?).getD 0
        let u := unesc (String.intercalate ":" rest)
        some (String.join (List.replicate n u))
    | _ => some (unesc s)

def fmtOptStr : Option String → String
  | none   => "NULL"
  | some s => "S:" ++ esc s

def fmtBool (b : Bool) : String := if b then "true" else "false"

def parseBytes (s : String) : Option (List UInt8) :=
  if s == "NULL" then none
  else if s == "EMPTY" then some []
  else
    some ((s.splitOn ",").map fun x => UInt8.ofNat ((x.toNat?).getD 0))

def parseInt (s : String) : Int := (s.toInt?).getD 0

def parseChunks (s : String) : Option (List String) :=
  if s == "NULL" then none
  else if s == "EMPTY" then some []
  else some ((s.splitOn ";").map unesc)

/-- Emits `fixed_result @@ current_model_result` so diff tool compares against both! -/
def evalLine (line : String) : String :=
  let p := line.splitOn "\t"
  match p with
  | ["CENTER", name] =>
      let r := fmtBool (isCenterPage (parseOptStr name))
      r ++ "@@" ++ r
  | ["SETTINGS", cat] =>
      let r := fmtBool (isSettingsCat (parseOptStr cat))
      r ++ "@@" ++ r
  | ["DRAFT_KEY", k] =>
      let r := fmtBool (isSurfaceDraftKey (parseOptStr k))
      r ++ "@@" ++ r
  | ["PREF", k, v] =>
      let r := fmtBool (isAllowedSurfacePref (parseOptStr k) (parseOptStr v))
      r ++ "@@" ++ r
  | ["API", m, pq] =>
      let f := fmtBool (isAllowedApiFixed (parseOptStr m) (parseOptStr pq))
      let c := fmtBool (isAllowedApi (parseOptStr m) (parseOptStr pq))
      f ++ "@@" ++ c
  | ["STREAM_GET", pq] =>
      let f := fmtBool (isAllowedStreamGetFixed (parseOptStr pq))
      let c := fmtBool (isAllowedStreamGet (parseOptStr pq))
      f ++ "@@" ++ c
  | ["ASSET", req] =>
      let f := fmtOptStr (resolveWebAssetFixed (parseOptStr req))
      let c := fmtOptStr (resolveWebAsset (parseOptStr req))
      f ++ "@@" ++ c
  | ["MIME", path] =>
      let f := esc (mimeForPathFixed (parseOptStr path))
      let c := esc (mimeForPath (parseOptStr path))
      f ++ "@@" ++ c
  | ["STRIP_Q", pq] =>
      let f := "S:" ++ esc (stripQueryFixed (parseOptStr pq))
      let c := match stripQueryOpt (parseOptStr pq) with
               | none   => "THROWS"
               | some s => "S:" ++ esc s
      f ++ "@@" ++ c
  | ["PATCH_HTML", html] =>
      let r := match patchIndexHtml (parseOptStr html) with
               | none   => "THROWS"
               | some s => "S:" ++ esc s
      r ++ "@@" ++ r
  | ["ASSEMBLE_JS", chunks, tail] =>
      let r := match assembleAppJs (parseChunks chunks) (parseOptStr tail) with
               | none   => "THROWS"
               | some s => "S:" ++ esc s
      r ++ "@@" ++ r
  | ["FONT_ID", pq] =>
      let r := esc (extractUserFontId (parseOptStr pq))
      r ++ "@@" ++ r
  | ["IMMUTABLE", pq] =>
      let f := fmtBool (isImmutableSurfaceAssetFixed (parseOptStr pq))
      let c := fmtBool (isImmutableSurfaceAsset (parseOptStr pq))
      f ++ "@@" ++ c
  | ["FONT_MIME", bs, len] =>
      let f := "S:" ++ esc (detectFontMimeFromHeaderFixed (parseBytes bs) (parseInt len))
      let c := match detectFontMimeFromHeader (parseBytes bs) (parseInt len) with
               | none   => "THROWS"
               | some s => "S:" ++ esc s
      f ++ "@@" ++ c
  | ["EVICT_TRIM", lvl] =>
      let r := fmtBool (shouldEvictStandbyOnTrim (parseInt lvl))
      r ++ "@@" ++ r
  | ["REUSE_PANE", d, rd, hp, lm] =>
      let r := fmtBool (canReuseStandbyPane (d == "1") (rd == "1") (hp == "1") (lm == "1"))
      r ++ "@@" ++ r
  | ["ATTACH_PORT", hs, ss, srs, hp, d] =>
      let r := fmtBool (shouldAttachPortNow (parseInt hs) (parseInt ss) (parseInt srs) (hp == "1") (d == "1"))
      r ++ "@@" ++ r
  | ["PING_SEQ", pq] =>
      let f := toString (parseReadyPingSeqFixed (parseOptStr pq))
      let c := toString (parseReadyPingSeq (parseOptStr pq))
      f ++ "@@" ++ c
  | _ => "ERR_CMD:" ++ line ++ "@@ERR_CMD:" ++ line

def main (args : List String) : IO Unit := do
  match args with
  | [inPath, outPath] =>
      let content ← IO.FS.readFile inPath
      let lines := (content.splitOn "\n").filter (fun l => !l.isEmpty)
      let outs := lines.map evalLine
      IO.FS.writeFile outPath (String.intercalate "\n" outs ++ "\n")
  | _ =>
      IO.eprintln "Usage: oracle_surface_policies.lean <inPath> <outPath>"
      IO.Process.exit 1
