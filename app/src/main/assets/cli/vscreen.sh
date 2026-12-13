#!/bin/sh
# vscreen — command-line client for Agent-VScreen @@VERSION@@ (talks to the app on 127.0.0.1; needs curl).
#
#   vscreen launch Settings
#   vscreen act "tap Search; type headphones; key enter until text:All"
#   vscreen help all
#
# Requests are signed (the token itself is never sent; replies are checked) when sha256sum, shasum or openssl exists.
# Pictures and last.txt are kept per connection and session. Run vscreen --shot-dir for the exact directory.
# Config: ~/.config/agent-vscreen/env (written by `install`, same names), overridden by environment variables:
#   VSCREEN_URL      default http://127.0.0.1:@@PORT@@
#   VSCREEN_TOKEN    the access token shown in the app
#   VSCREEN_SESSION  who owns the screen (default "default"; one session at a time)
#   VSCREEN_SHOT_DIR root for per-session folders (default $TMPDIR/vscreen-shots or /tmp/vscreen-shots)
#   VSCREEN_SHOTS    "none" = do not download pictures (the text keeps their URLs)
#   VSCREEN_SHOT_KEEP how many pictures to keep per session (default 40; removed on successful done / release)
#   VSCREEN_NO_UPDATE  set = this script never replaces itself when the app is updated
#   VSCREEN_PROXY    a proxy to reach the phone through (e.g. socks5h://127.0.0.1:1055 for a userspace Tailscale);
#                    without it a remote address follows the usual http_proxy / no_proxy variables

CLI_VERSION="@@VERSION@@"
CLI_PORT="@@PORT@@"
strict=
if [ "$1" = "install" ] && [ "$2" = "--strict" ]; then strict=1; shift 2; set -- install "$@"; fi
umask 077
CONF_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/agent-vscreen"
# The file holds the same names as the environment (VSCREEN_URL / VSCREEN_TOKEN); a variable already set wins.
# It is read line by line, not sourced, so it can never override what the caller set. Old *_SAVED names still work.
conf() { [ -f "$CONF_DIR/env" ] && sed -n -e "s/^$1=//p" -e "s/^$1_SAVED=//p" "$CONF_DIR/env" | head -n1; }
URL="${VSCREEN_URL:-$(conf VSCREEN_URL)}"; URL="${URL:-http://127.0.0.1:$CLI_PORT}"
BASE_URL="$URL"
TOKEN="${VSCREEN_TOKEN:-$(conf VSCREEN_TOKEN)}"
SESSION="${VSCREEN_SESSION:-default}"
SHOT_ROOT="${VSCREEN_SHOT_DIR:-${TMPDIR:-/tmp}/vscreen-shots}"

# 1.3: only the phone itself (127.0.0.1 / localhost) skips proxies. A remote phone is reached the way this machine
# reaches anything (http_proxy / no_proxy), or through VSCREEN_PROXY; before, every proxy was ignored and callers that
# can only get out through one (a cloud container, a company network) could not connect.
PROXY="${VSCREEN_PROXY:-$(conf VSCREEN_PROXY)}"
case "$URL" in
  http://127.0.0.1:*|http://localhost:*|http://\[::1\]:*) c() { curl --noproxy '*' "$@"; } ;;
  # 1.3 beta8: VSCREEN_PROXY wins over no_proxy (a container's no_proxy often lists 100.64.0.0/10, which made curl
  # skip the proxy and fail at once).
  *) if [ -n "$PROXY" ]; then c() { curl --noproxy '' --proxy "$PROXY" "$@"; }; else c() { curl "$@"; }; fi ;;
esac

# ── signing ──────────────────────────────────────────────────────────────────────────────────────────────────────
# K = sha256hex(token secret). A request carries the token's id, the time, a random nonce and
# sha256hex(K \n time \n nonce \n METHOD \n target \n sha256hex(body) \n K): the app can check who sent it and that
# nothing was changed, and the token never travels. The reply carries X-VScreen-Proof, checked the same way.
if command -v sha256sum >/dev/null 2>&1; then sha() { sha256sum | cut -d' ' -f1; }
elif command -v shasum >/dev/null 2>&1; then sha() { shasum -a 256 | cut -d' ' -f1; }
elif command -v openssl >/dev/null 2>&1; then sha() { openssl dgst -sha256 | sed 's/^.*= *//'; }
else sha() { return 1; }; NOSIGN=1; fi
key_for_token() {
case "$TOKEN" in
  avs_*_*) KID=$(printf '%s' "$TOKEN" | cut -d_ -f2); SECRET=$(printf '%s' "$TOKEN" | cut -d_ -f3-) ;;
  *) KID=main; SECRET="$TOKEN" ;;
esac
K=
[ -z "$NOSIGN" ] && K=$(printf '%s' "$SECRET" | sha)
}
key_for_token
hex() { od -An -v -tx1 | tr -d ' \n'; }

# Use the configured endpoint (not the discovered fallback port) so the directory is stable across reconnects.
# Never put the credential or a caller-controlled path component in filenames. Unsigned clients fall back to
# an exact encoding of the non-secret endpoint/key id/session tuple, split below the filename length limit.
SESSION=$(printf '%s' "$SESSION" | LC_ALL=C tr -c 'A-Za-z0-9_.:-' '_' | cut -c1-64)
shot_key=
if [ -z "$NOSIGN" ] && [ -n "$K" ]; then
  shot_key=$(printf '%s\000%s\000%s\000%s' "$BASE_URL" "$KID" "$SESSION" "$K" | sha)
fi
if [ -z "$shot_key" ]; then
  # URLs may contain userinfo. It is not a local server identity and must not go into the cache path.
  shot_endpoint=$(printf '%s' "$BASE_URL" | sed 's|^\([^:]*://\)[^/]*@|\1|')
  shot_key="unsigned/$(printf '%s\000%s\000%s' "$shot_endpoint" "$KID" "$SESSION" | hex | sed 's/.\{80\}/&\//g;s/\/$//')/cache"
fi
case "$SHOT_ROOT" in /*) ;; *) SHOT_ROOT="$(pwd)/$SHOT_ROOT" ;; esac
SHOT_DIR="$SHOT_ROOT/sessions/$shot_key"
if [ "$1" = "--shot-dir" ] && [ "$#" -eq 1 ]; then printf '%s\n' "$SHOT_DIR"; exit 0; fi

if ! command -v curl >/dev/null 2>&1; then
  echo "vscreen: «需要 curl（Termux: pkg install curl；Alpine: apk add curl；Debian: apt install curl）|needs curl (Termux: pkg install curl; Alpine: apk add curl; Debian: apt install curl)»" >&2; exit 3
fi

# 1.4.0-beta15: on this phone the service takes the first free port of the ten from the set one (another app, or a
# copy of the app in a parallel space, may hold the set port). Find it: the instance that holds THIS token answers
# /v2/ping?me=<id>&n=<nonce> with sha256hex(K \n nonce \n ping \n K); nobody else can. A port that times out (a frozen
# holder) ends the search during normal calls (the wake-up below handles a frozen app), while install / post-wake scans all.
pidof_app() { sed -n 's/.*"pid":\([0-9]*\).*/\1/p' "$@" | head -n1; }
find_port() {
  port_proven=; port_seen=; app_pid=; primary_error=
  [ -n "$NOSIGN" ] || [ -z "$TOKEN" ] && return 0
  case "$URL" in http://127.0.0.1:*|http://localhost:*) ;; *) return 0 ;; esac
  _b=${URL%:*}; _p0=${URL##*:}; _p0=${_p0%%/*}
  case "$_p0" in ''|*[!0-9]*) return 0 ;; esac
  _n=$(od -An -N8 -tx1 /dev/urandom | tr -d ' \n')
  _w=$(printf '%s\n%s\nping\n%s' "$K" "$_n" "$K" | sha)
  _i=0
  while [ $_i -lt 10 ]; do
    _p=$((_p0 + _i)); _i=$((_i + 1))
    [ $_p -gt 65535 ] && break
    _r=$(c -s -m 2 "$_b:$_p/v2/ping?me=$KID&n=$_n" 2>/dev/null); _rc=$?
    [ "$_i" -ne 1 ] || primary_error=$_rc
    if [ "$_rc" -eq 0 ]; then
      case "$_r" in *'"app":"agent-vscreen"'*) port_seen=1 ;; esac
      case "$_r" in *"\"you\":\"$_w\""*)
        URL="$_b:$_p"; port_proven=1; app_pid=$(printf '%s' "$_r" | pidof_app); return 0 ;;
      esac
    fi
    [ "$1" != "all" ] && [ $_rc -eq 28 ] && [ $_i -eq 1 ] && return 0
  done
  return 0
}

# curl may receive an interim response or a proxy CONNECT response before the app's.
http_status() { awk '/^HTTP\/[0-9.]+ / { code=$2 } END { sub(/\r$/, "", code); print code }' "$1"; }

# req METHOD TARGET BODYFILE HEADERFILE OUTFILE [curl args…]: one request, signed when possible. Returns curl's status;
# 90 when the reply's proof is wrong.
req() {
  m="$1"; t="$2"; bf="$3"; hf="$4"; of="$5"; shift 5
  if [ -n "$NOSIGN" ]; then
    if [ "$m" = "GET" ]; then c -sS -H "X-VScreen-Client: cli" -D "$hf" -o "$of" -H "Authorization: Bearer $TOKEN" "$@" "$URL$t"
    else c -sS -H "X-VScreen-Client: cli" -X "$m" -D "$hf" -o "$of" -H "Authorization: Bearer $TOKEN" --data-binary "@$bf" "$@" "$URL$t"; fi
    return $?
  fi
  ts=$(date +%s); nonce=$(od -An -N12 -tx1 /dev/urandom | tr -d ' \n')
  bh=$(sha < "$bf")
  sig=$(printf '%s\n%s\n%s\n%s\n%s\n%s\n%s' "$K" "$ts" "$nonce" "$m" "$t" "$bh" "$K" | sha)
  if [ "$m" = "GET" ]; then
    c -sS -H "X-VScreen-Client: cli" -D "$hf" -o "$of" -H "X-VScreen-Key: $KID" -H "X-VScreen-Time: $ts" -H "X-VScreen-Nonce: $nonce" -H "X-VScreen-Sign: $sig" "$@" "$URL$t"
  else
    c -sS -H "X-VScreen-Client: cli" -X "$m" -D "$hf" -o "$of" -H "X-VScreen-Key: $KID" -H "X-VScreen-Time: $ts" -H "X-VScreen-Nonce: $nonce" -H "X-VScreen-Sign: $sig" --data-binary "@$bf" "$@" "$URL$t"
  fi
  rq=$?; [ $rq -ne 0 ] && return $rq
  got=$(tr -d '\r' < "$hf" | sed -n 's/^[Xx]-[Vv][Ss]creen-[Pp]roof: *//p' | head -n1)
  st=$(http_status "$hf")
  # Refusals made before the token was checked (401/403/429…) carry no proof; a 200 to a signed request always does.
  if [ "$st" = "200" ]; then
    want=$(printf '%s\n%s\nresp\n%s\n%s' "$K" "$nonce" "$(sha < "$of")" "$K" | sha)
    [ "$got" = "$want" ] || return 90
  fi
  return 0
}

# The skill: how an agent should use vscreen (and not build its own virtual screen or reach for adb). Nothing is
# written into any agent's own folders: install prints it for the agent to save as its own skill / memory, and keeps
# a copy in $CONF_DIR/SKILL.md (refreshed when the app is updated).
skill_sync() {
  mkdir -p "$CONF_DIR" && c -fsS "$URL/skill" -o "$CONF_DIR/SKILL.md.new" || return 0
  mv -f "$CONF_DIR/SKILL.md.new" "$CONF_DIR/SKILL.md"
  if [ "$1" = "show" ]; then
    # 1.1.6: short. The request to remember comes from the user's own message (copied from the app), not from here.
    echo
    echo "«要记住的说明（存进你的长期记忆，存好后执行 vscreen remembered \"<存在哪里>\"）：|Note to remember (save it in your long-term memory, then run vscreen remembered \"<where you saved it>\"):»"
    c -fsS "$URL/memory" 2>/dev/null || echo "«（取不到，见 $CONF_DIR/SKILL.md）|(could not fetch it; see $CONF_DIR/SKILL.md)»"
    echo
    echo "«完整的 skill 版本在 $CONF_DIR/SKILL.md；用法速查：vscreen guide|The full skill version is in $CONF_DIR/SKILL.md; quick usage: vscreen guide»"
  else
    echo "«（skill 已随 App 更新：$CONF_DIR/SKILL.md，如果你存过旧版，请换成新的）|(the skill was updated with the app: $CONF_DIR/SKILL.md; if you saved an old copy, replace it)»" >&2
  fi
}

# Loopback port discovery without a token yet (used before exchanging a one-time onboarding code).
find_app_port() {
  case "$URL" in http://127.0.0.1:*|http://localhost:*) ;; *) return 0 ;; esac
  _b=${URL%:*}; _p0=${URL##*:}; _p0=${_p0%%/*}
  case "$_p0" in ''|*[!0-9]*) return 0 ;; esac
  _i=0
  while [ $_i -lt 10 ]; do
    _p=$((_p0 + _i)); _i=$((_i + 1))
    [ $_p -gt 65535 ] && break
    _r=$(c -s -m 2 "$_b:$_p/v2/ping" 2>/dev/null)
    case "$_r" in *'"app":"agent-vscreen"'*) [ $_p -ne $_p0 ] && URL="$_b:$_p"; return 0 ;; esac
  done
  return 0
}

tmp=$(mktemp -d "${TMPDIR:-/tmp}/vscreen.XXXXXX") || exit 3
stage_bin=; stage_env=; exchanged=
clean_temp() {
  [ -z "$stage_bin" ] || rm -f "$stage_bin"
  [ -z "$stage_env" ] || rm -f "$stage_env"
  rm -rf "$tmp"
}
trap clean_temp EXIT
trap 'exit 3' INT TERM
: > "$tmp/empty"

# cli-i18n:begin
# Generated by tools/i18n/strings.py. Do not edit.
connect_text() {
  case "$1" in
    cli_connect_authorized) printf '%s\n' '«手机已响应，授权验证通过。|The phone responded and authorization was verified.»' ;;
    cli_connect_bad_proof) printf '%s\n' '«无法验证服务器响应的签名。|The server response signature could not be verified.»' ;;
    cli_connect_blocked) printf '%s\n' '«手机尚未就绪。|The phone is not ready.»' ;;
    cli_connect_cannot_write_config) printf '%s\n' '«无法写入配置文件。|The configuration file could not be written.»' ;;
    cli_connect_cannot_write_directory) printf '%s\n' '«无法写入安装目录或配置目录。|The install or configuration directory cannot be written.»' ;;
    cli_connect_cannot_write_executable) printf '%s\n' '«无法写入可执行文件。|The executable could not be written.»' ;;
    cli_connect_code_consumed) printf '%s\n' '«一次性接入码已兑换，未保存新令牌。请在手机上处理未使用的配对，再生成新接入码。|The one-time code was exchanged, but no new token was saved. Review the unused pairing on the phone before requesting a new code.»' ;;
    cli_connect_code_format) printf '%s\n' '«一次性接入码格式无效。|The one-time setup code format is invalid.»' ;;
    cli_connect_code_rejected) printf '%s\n' '«一次性接入码无效、已过期或已使用。请在接入页生成新接入码。|The one-time setup code is invalid, expired, or already used. Generate a new code on the Connect page.»' ;;
    cli_connect_denied) printf '%s\n' '«服务器拒绝了授权请求。请检查配对凭据和接入设置。|The server refused authorization. Check pairing credentials and access settings.»' ;;
    cli_connect_download_failed) printf '%s\n' '«未能下载可执行文件，未替换现有文件。|The executable download failed. Existing files were not replaced.»' ;;
    cli_connect_exchange_failed) printf '%s\n' '«未能兑换接入码。请检查手机服务、地址和端口。|The setup code could not be exchanged. Check the phone service, address, and port.»' ;;
    cli_connect_install_ready) printf '%s\n' '«已连接：使用 vscreen help 查看用法。|Connected: use vscreen help for usage.»' ;;
    cli_connect_legacy) printf '%s\n' '«已连接：此应用版本不支持就绪检查。|Connected: this app version does not support readiness checks.»' ;;
    cli_connect_no_privilege) printf '%s\n' '«Shizuku 或 Root 权限不可用。请在手机的接入页检查权限。|Shizuku or Root access is unavailable. Check access settings on the phone.»' ;;
    cli_connect_no_token) printf '%s\n' '«未配置接入令牌，未验证连接或授权。|No access token is configured. Connection and authorization were not verified.»' ;;
    cli_connect_partial_install) printf '%s\n' '«已替换可执行文件，但未保存配置。|The executable was replaced, but the configuration was not saved.»' ;;
    cli_connect_ready) printf '%s\n' '«手机已就绪，可接收命令。|The phone is ready to receive commands.»' ;;
    cli_connect_ready_unknown) printf '%s\n' '«无法从手机响应确认就绪状态。|The phone response did not establish readiness.»' ;;
    cli_connect_recheck) printf '%s\n' '«使用 vscreen --check 重新检查连接与就绪状态。|Use vscreen --check to verify the connection and readiness again.»' ;;
    cli_connect_screen_not_checked) printf '%s\n' '«未检查副屏内容。|Screen contents were not checked.»' ;;
    cli_connect_service_off) printf '%s\n' '«服务已关闭。请在手机上检查服务设置。|The service is turned off. Check the service settings on the phone.»' ;;
    cli_connect_signed_download_failed) printf '%s\n' '«未能通过授权下载可执行文件，未替换现有文件。|The authenticated executable download failed. Existing files were not replaced.»' ;;
    cli_connect_signing_needed) printf '%s\n' '«严格安装需要 sha256sum、shasum 或 openssl。|Strict installation requires sha256sum, shasum, or openssl.»' ;;
    cli_connect_thermal) printf '%s\n' '«温控已暂停服务。请在手机上查看温控状态。|Thermal protection has paused the service. Check its status on the phone.»' ;;
    cli_connect_unavailable) printf '%s\n' '«服务器已响应，但无法确认授权或就绪状态。|The server responded, but authorization and readiness could not be confirmed.»' ;;
    cli_connect_unreachable) printf '%s\n' '«无法连接手机，未检查授权。请检查服务、地址和端口。|The phone could not be reached. Authorization was not checked; check the service, address, and port.»' ;;
    cli_connect_unsigned) printf '%s\n' '«服务器已接受令牌，但未验证响应签名。|The server accepted the token, but the response was not verified by signature.»' ;;
    cli_connect_user_stopped) printf '%s\n' '«agent 已被用户停止，请在手机上查看。|The user stopped the agent. Check it on the phone.»' ;;
    cli_connect_verification_no_write) printf '%s\n' '«严格安装验证未通过，未替换现有文件。|Strict installation verification failed. Existing files were not replaced.»' ;;
  esac
}
# cli-i18n:end

# Readiness is separate from installation and does not run status, wake the phone or read the screen.
# All 200 replies are checked by req() when signed; legacy status or an unsigned ping are not readiness evidence.
check_connection() {
  check_kind=unknown
  if [ -z "$TOKEN" ]; then
    connect_text cli_connect_no_token
    connect_text cli_connect_screen_not_checked
    return 2
  fi
  req GET "/v2/ready" "$tmp/empty" "$tmp/check.h" "$tmp/check.b" -m 5 2>/dev/null
  _cr=$?
  _cs=$(http_status "$tmp/check.h" 2>/dev/null)
  case "$_cr:$_cs" in
    0:200)
      _compact=$(tr -d '[:space:]' < "$tmp/check.b")
      case "$_compact" in
        *'"ready":true,'*|*'"ready":true}'*) check_kind=ready ;;
        *'"ready":false,'*|*'"ready":false}'*) check_kind=blocked ;;
      esac
      if [ -z "$NOSIGN" ]; then connect_text cli_connect_authorized; else connect_text cli_connect_unsigned; fi
      case "$check_kind" in
        ready) connect_text cli_connect_ready ;;
        blocked)
          connect_text cli_connect_blocked
          _blocks=$(printf '%s' "$_compact" | sed -n 's/.*"blocking":\[\([a-z0-9_",]*\)\].*/\1/p' | cut -c1-250 | tr -d '"' | tr ',' ' ')
          for _block in $_blocks; do
            case "$_block" in
              no_privilege) connect_text cli_connect_no_privilege ;;
              service_off) connect_text cli_connect_service_off ;;
              user_stopped) connect_text cli_connect_user_stopped ;;
              thermal_stop) connect_text cli_connect_thermal ;;
            esac
          done ;;
        *) connect_text cli_connect_ready_unknown ;;
      esac
      connect_text cli_connect_screen_not_checked
      if [ -n "$NOSIGN" ] && [ -n "$strict" ]; then return 2; fi
      [ "$check_kind" = ready ]; return $? ;;
    0:404) if [ -n "$port_proven" ]; then
        check_kind=legacy
        connect_text cli_connect_legacy
      else
        connect_text cli_connect_unavailable
      fi ;;
    0:401|0:403) connect_text cli_connect_denied ;;
    90:*) connect_text cli_connect_bad_proof ;;
    0:*) connect_text cli_connect_unavailable ;;
    *) connect_text cli_connect_unreachable ;;
  esac
  connect_text cli_connect_screen_not_checked
  return 2
}

if [ "$1" = "--check" ] && [ "$#" -eq 1 ]; then
  find_port all
  check_connection
  exit $?
fi

install_failed() {
  connect_text "$1" >&2
  if [ -n "$exchanged" ]; then connect_text cli_connect_code_consumed >&2; fi
  exit 3
}

if [ "$1" = "install" ]; then
  code=""; tok=""; dest=""
  if [ -n "$VSCREEN_CODE" ]; then
    code="$VSCREEN_CODE"; dest="$2"
  else
    case "$2" in
      avc_*) code="$2"; dest="$3" ;;
      *) tok="$2"; dest="$3" ;;
    esac
  fi
  [ -n "$code$tok" ] || { echo "«用法: VSCREEN_CODE=<接入码> sh -s -- install [--strict] [安装目录] 或 vscreen install [--strict] <令牌> [安装目录]|usage: VSCREEN_CODE=<code> sh -s -- install [--strict] [dir] or vscreen install [--strict] <token> [dir]»" >&2; exit 2; }
  if [ -n "$strict" ] && [ -n "$NOSIGN" ]; then
    install_failed cli_connect_signing_needed
  fi
  if [ -z "$dest" ]; then
    for d in "$PREFIX/bin" "$HOME/.local/bin" /usr/local/bin; do
      [ -n "$d" ] && [ "$d" != "/bin" ] || continue
      mkdir -p "$d" 2>/dev/null && [ -w "$d" ] && { dest="$d"; break; }
    done
  fi
  [ -z "$dest" ] || case "$dest" in /*) ;; *) dest="$(pwd)/$dest" ;; esac
  if [ -z "$dest" ] || ! mkdir -p "$dest" "$CONF_DIR" || [ -d "$dest/vscreen" ] || [ -d "$CONF_DIR/env" ]; then
    install_failed cli_connect_cannot_write_directory
  fi
  stage_bin=$(mktemp "$dest/.vscreen.XXXXXX") || install_failed cli_connect_cannot_write_executable
  stage_env=$(mktemp "$CONF_DIR/.env.XXXXXX") || install_failed cli_connect_cannot_write_config
  if [ -n "$code" ]; then
    case "$code" in
      avc_*[!A-Za-z0-9_]*|*[!A-Za-z0-9_]*) connect_text cli_connect_code_format >&2; exit 2 ;;
    esac
    find_app_port
    _ex="$tmp"
    printf '{"code":"%s"}' "$code" > "$_ex/req"
    c -sS -m 15 -X POST -H "Content-Type: application/json; charset=utf-8" -H "Accept: application/json" \
      -D "$_ex/h" -o "$_ex/b" --data-binary "@$_ex/req" "$URL/v2/pair/exchange"
    _rc=$?
    _st=$( [ $_rc -eq 0 ] && http_status "$_ex/h" || echo 0 )
    if [ "$_st" = "200" ]; then
      tok=$(sed -n 's/.*"token":"\([^"]*\)".*/\1/p' "$_ex/b" | head -n1)
    fi
    if [ -z "$tok" ]; then
      _err=$(sed -n 's/.*"code":"\([^"]*\)".*/\1/p' "$_ex/b" | head -n1)
      if [ "$_err" = "CODE_INVALID_OR_EXPIRED" ] || [ "$_st" = "401" ]; then
        connect_text cli_connect_code_rejected >&2
      else
        connect_text cli_connect_exchange_failed >&2
      fi
      exit 1
    fi
    exchanged=1
  fi
  TOKEN="$tok"; key_for_token
  URL="$BASE_URL"; find_port all
  check_connection > "$tmp/check.text"; check_rc=$?
  if [ -n "$strict" ] && [ "$check_rc" -ne 0 ]; then
    cat "$tmp/check.text" >&2
    install_failed cli_connect_verification_no_write
  fi
  # A strict install fetches only the authenticated script. Default install keeps support for older phones.
  if [ -n "$strict" ]; then
    req GET /v2/cli "$tmp/empty" "$tmp/cli.h" "$stage_bin" -m 15 2>/dev/null
    if [ $? -ne 0 ] || [ "$(http_status "$tmp/cli.h" 2>/dev/null)" != 200 ]; then
      install_failed cli_connect_signed_download_failed
    fi
  else
    tid=$(printf '%s' "$tok" | sed -n 's/^avs_\([a-z0-9]*\)_.*/\1/p')
    c -fsS -m 15 "$URL/cli?via=install&id=$tid" -o "$stage_bin" || install_failed cli_connect_download_failed
  fi
  [ -s "$stage_bin" ] && chmod 700 "$stage_bin" || install_failed cli_connect_cannot_write_executable
  SAVE_URL="$BASE_URL"
  if [ -z "$NOSIGN" ]; then
    case "$BASE_URL" in http://127.0.0.1:*|http://localhost:*)
      _sb=${BASE_URL%:*}; _sp=${BASE_URL##*:}; _sp=${_sp%%/*}
      case "$_sp:$CLI_PORT" in *[!0-9:]*|:*|*:) ;; *)
        [ "$_sp" -ge "$CLI_PORT" ] && [ "$_sp" -lt $((CLI_PORT + 10)) ] && SAVE_URL="$_sb:$CLI_PORT" ;;
      esac ;;
    esac
  fi
  (printf 'VSCREEN_URL=%s\nVSCREEN_TOKEN=%s\n' "$SAVE_URL" "$tok" &&
    { [ -z "$PROXY" ] || printf 'VSCREEN_PROXY=%s\n' "$PROXY"; }) > "$stage_env" &&
    chmod 600 "$stage_env" || install_failed cli_connect_cannot_write_config
  mv -f "$stage_bin" "$dest/vscreen" || install_failed cli_connect_cannot_write_executable
  stage_bin=
  mv -f "$stage_env" "$CONF_DIR/env" || install_failed cli_connect_partial_install
  stage_env=
  cat "$tmp/check.text"
  echo "«已安装：$dest/vscreen（令牌已安全存进 $CONF_DIR/env）|Installed: $dest/vscreen (token saved safely in $CONF_DIR/env)»"
  [ -z "$strict" ] && skill_sync show
  case ":$PATH:" in *":$dest:"*) ;; *) echo "«注意：$dest 不在 PATH 里，用全路径调用或加进 PATH|Note: $dest is not on PATH; call it by full path or add it to PATH»" ;; esac
  case "$check_kind" in
    ready) connect_text cli_connect_install_ready ;;
    legacy) : ;;
    *) connect_text cli_connect_recheck ;;
  esac
  exit 0
fi

find_port

# For signed loopback calls, use the token proof before posting. Wake/re-discover only here, before any POST.
# Old v2 apps that don't answer the challenge can still prove themselves via the signed CLI asset.
verify_local() {
  [ -z "$NOSIGN" ] && [ -n "$TOKEN" ] || return 0
  case "$URL" in http://127.0.0.1:*|http://localhost:*) ;; *) return 0 ;; esac
  [ -z "$port_proven" ] || return 0
  if [ -z "$port_seen" ] && command -v am >/dev/null 2>&1; then
    _wu=$(id -u 2>/dev/null); case "$_wu" in ''|*[!0-9]*) _wu=0 ;; esac; _wu=$((_wu / 100000))
    _wb=$(am broadcast --user "$_wu" -n com.kilon.agentvscreen/.host.WakeReceiver -a com.kilon.agentvscreen.WAKE 2>&1)
    case "$_wb" in *'data="blocked"'*)
      echo 'vscreen: NOT_READY «用户关闭了服务，未发送命令。|The user turned the service off; the command was not sent.»' >&2
      return 3 ;;
    esac
    for i in 1 2 3; do
      sleep 2; URL="$BASE_URL"; find_port all
      [ -z "$port_proven" ] || return 0
      [ -z "$port_seen" ] || break
    done
  elif [ -z "$port_seen" ] && [ "$primary_error" = 28 ]; then
    URL="$BASE_URL"; find_port all
    [ -z "$port_proven" ] || return 0
  fi
  if [ -n "$port_seen" ] && req GET /v2/cli "$tmp/empty" "$tmp/verify.h" "$tmp/verify.b" -m 5 2>/dev/null &&
     [ "$(http_status "$tmp/verify.h")" = 200 ]; then
    port_proven=1; return 0
  fi
  if [ -n "$port_seen" ]; then
    echo 'vscreen: BAD_TOKEN «未能验证手机实例，未发送命令。请从 App 重新复制接入配置。|Could not verify the phone instance; the command was not sent. Copy the connection settings again from the app.»' >&2
  else
    echo "vscreen: NOT_READY «Agent-VScreen 未就绪（$URL），未发送命令。请检查 App 首页的服务状态。|Agent-VScreen is not ready ($URL); the command was not sent. Check service status on the app home page.»" >&2
  fi
  return 3
}
verify_local || exit $?

if [ "$1" = "events" ] && [ "$2" = "--raw" ]; then
  req GET "/v2/events?session=$SESSION&wait=${3:-0}" "$tmp/empty" "$tmp/h" "$tmp/b"; rc=$?
  if [ "$rc" -eq 0 ] && [ "$(http_status "$tmp/h")" != 200 ]; then rc=1; fi
  cat "$tmp/b" 2>/dev/null; echo; exit $rc
fi

# The arguments, one per line, hex-encoded: any text (quotes, newlines, any language) arrives exactly as given.
: > "$tmp/body"
for a in "$@"; do
  if [ -z "$a" ]; then echo 00 >> "$tmp/body"; else printf '%s' "$a" | hex >> "$tmp/body"; echo >> "$tmp/body"; fi
done
# Reuse the authenticated discovery PID when present. Otherwise the specified remote URL is not a port scan.
# Defer watchdog I/O until the command is still awaiting a reply: five seconds if a ping just proved the app,
# one second otherwise. Keep the existing 20-second periodic / three-miss liveness policy thereafter.
watch_post() {
  wp0=$app_pid; miss=0; first=1; delay=1
  [ -z "$port_proven" ] || delay=5
  while kill -0 "$1" 2>/dev/null; do
    i=0; while [ "$i" -lt "$delay" ] && kill -0 "$1" 2>/dev/null; do sleep 1; i=$((i + 1)); done
    kill -0 "$1" 2>/dev/null || break
    to=8; [ -z "$first" ] || to=5
    if c -sS -m "$to" -o "$tmp/ping2" "$URL/v2/ping" 2>/dev/null; then
      # An HTTP refusal (e.g. busy) is still a response; only an app ping can supply a PID.
      miss=0
      if grep -q '"app":"agent-vscreen"' "$tmp/ping2"; then
        wp=$(pidof_app < "$tmp/ping2")
        if [ -n "$wp0" ] && [ -n "$wp" ] && [ "$wp" != "$wp0" ]; then echo restarted > "$tmp/lost"; break; fi
        [ -n "$wp0" ] || wp0=$wp
      fi
    else
      if [ -n "$first" ] && [ -z "$port_proven" ]; then echo unreachable > "$tmp/lost"; break; fi
      miss=$((miss + 1)); [ "$miss" -lt 3 ] || { echo silent > "$tmp/lost"; break; }
    fi
    first=; delay=20
  done
  if [ -s "$tmp/lost" ]; then command -v pkill >/dev/null 2>&1 && pkill -P "$1" 2>/dev/null; kill "$1" 2>/dev/null; fi
}
# Never resend a POST after an ambiguous result, even with a request id: a new app process has no record of it.
# The request id still appears in the server's receipt for manual reconciliation.
rid="c$$-$(date +%s)-$(od -An -N4 -tx1 /dev/urandom 2>/dev/null | tr -d ' \n')"
target="/v2/run?format=text&session=$SESSION&request_id=$rid"
# 1.3 beta4: why a remote phone does not answer, as precisely as this machine can tell. With the tailscale command
# here, a Tailscale ping separates "the phone's node is offline" (service off or paused, phone offline, login needed)
# from "the node is up but the app does not answer". Either way the user gets the one place to look.
remote_probe() {
  _rh=$(printf '%s' "$URL" | sed 's#^[a-z]*://##; s#[:/].*##'); _rv=
  if command -v tailscale >/dev/null 2>&1; then
    # Only a ping that went out and got nothing back says "offline"; a tailscale command that cannot reach its own
    # daemon (userspace or another socket) knows nothing about the phone.
    _ro=$(tailscale ping -c 1 --timeout 3s "$_rh" 2>&1); case "$_ro" in *pong*) _rv=up ;; *"timed out"*|*"no reply"*|*offline*) _rv=down ;; esac
  fi
}
remote_why() {
  if [ "$1" = en ]; then
    case $_rv in
      up) echo "The phone is online in Tailscale, but Agent-VScreen does not answer: the app may be frozen or restarting. Ask the user to open Agent-VScreen." ;;
      down) echo "The phone's Tailscale node is offline. Usually the user's choice, not a fault: the service is On demand (devices elsewhere cannot wake it; it is online during a booked window or after an agent on the phone woke it) or Off. Next: the phone is offline or the built-in Tailscale needs logging in again. Ask the user to open Agent-VScreen and read the state at the top of its home page; for access at any time, choose Always on with the power button." ;;
      *) echo "The phone did not answer. Most likely the user's choice, not a fault: the service is On demand (devices elsewhere cannot wake it; it is online during a booked window) or Off. Next: the phone is offline, its built-in Tailscale logged out, or less often the system froze the app. Ask the user to open Agent-VScreen and read the state at the top of its home page; for access at any time, choose Always on with the power button." ;;
    esac
  else
    case $_rv in
      up) echo "手机在 Tailscale 上在线，但 Agent-VScreen 没有回应：可能被系统冻结或正在重启。请用户打开一次 Agent-VScreen。" ;;
      down) echo "手机的 Tailscale 节点不在线。通常是用户的选择而不是故障：服务是“按需”（其它设备叫不醒它，只在预约时间里或手机上的 agent 叫醒后在线）或“关闭”。其次是手机没网，或内置 Tailscale 要重新登录。请用户打开 Agent-VScreen 看首页顶上的状态；要随时连得上，在右上角电源键里选“常驻”。" ;;
      *) echo "手机没有回应。多半是用户的选择而不是故障：服务是“按需”（其它设备叫不醒它，只在预约时间里在线）或“关闭”。其次是手机没网、内置 Tailscale 掉了登录，少数情况是系统把 App 冻结了。请用户打开 Agent-VScreen 看首页顶上的状态；要随时连得上，在右上角电源键里选“常驻”。" ;;
    esac
  fi
}
post() { req POST "$target" "$tmp/body" "$tmp/h" "$tmp/b" --connect-timeout 5 -H "Content-Type: application/x-vscreen-hex" -H "Accept: text/plain"; }
post & ppid=$!
watch_post "$ppid" </dev/null >/dev/null 2>&1 & wpid=$!
wait "$ppid"; rc=$?
command -v pkill >/dev/null 2>&1 && pkill -P "$wpid" 2>/dev/null
kill "$wpid" 2>/dev/null; wait "$wpid" 2>/dev/null
if [ -s "$tmp/lost" ] && [ "$rc" -ne 0 ]; then
  case "$(cat "$tmp/lost")" in
    restarted) echo "vscreen: APP_RESTARTED «执行时手机服务重启，结果未知，未重发。请核对收据或现场后再决定。|The app restarted during the command. Its outcome is unknown and the command was not resent. Check its receipt or the device before retrying.»" >&2 ;;
    *) remote_probe 2>/dev/null; echo "vscreen: NOT_READY «执行时手机停止应答，结果未知，未重发。|The phone stopped answering during the command. Its outcome is unknown and the command was not resent.» $(remote_why en)" >&2 ;;
  esac
  echo "request_id=$rid" >&2
  exit 3
fi
# The POST sets a connect timeout and no overall one, so curl 28 means the connection was never made: the command was
# not sent (2.0.4-beta7; it was reported as "may have executed" since beta2). Only a connection that broke after it
# was made leaves the result unknown.
if [ "$rc" -eq 28 ] && [ ! -s "$tmp/h" ]; then
  case "$URL" in
    http://127.0.0.1:*|http://localhost:*) echo "vscreen: NOT_READY «Agent-VScreen 5 秒内没有接受连接（$URL），命令没有发出：多半是系统把它冻结在后台了。请用户打开一次 Agent-VScreen。|Agent-VScreen did not accept the connection within 5 s ($URL); the command was not sent. The system most likely froze it in the background: ask the user to open Agent-VScreen once.»" >&2 ;;
    *) remote_probe; echo "vscreen: NOT_READY «5 秒内连不上手机（$URL），命令没有发出。$(remote_why)|could not reach the phone within 5 s ($URL); the command was not sent. $(remote_why en)»" >&2 ;;
  esac
  exit 3
fi
case "$rc" in
  18|28|52|56)
    echo "vscreen: RESULT_UNKNOWN «连接在收到完整回包前中断。命令可能已经执行，未重发。|The connection closed before a complete response. The command may have executed and was not resent.» request_id=$rid" >&2
    exit 3 ;;
esac
if [ $rc -eq 90 ]; then
  echo "vscreen: «回复的校验不对：回复不是这台手机上的 Agent-VScreen 发出的，或在路上被改过。结果没有采用。|the reply failed verification: it did not come from Agent-VScreen on this phone, or it was changed on the way. The result was discarded.»" >&2
  exit 3
fi
if [ $rc -ne 0 ]; then
  case "$URL" in
    http://127.0.0.1:*|http://localhost:*) echo "vscreen: NOT_READY «Agent-VScreen 没在运行（$URL，curl $rc）。这不是故障，不用修：请用户打开一次 Agent-VScreen；手机重启过的话先启动 Shizuku。|Agent-VScreen is not running ($URL, curl $rc). This is not a fault and needs no repair: ask the user to open Agent-VScreen once; after a phone restart, start Shizuku first.»" >&2 ;;
    *) if [ -n "$PROXY" ]; then case $rc in 5|7|97)
         echo "vscreen: «连不上本机的代理 $PROXY（curl $rc），请求没有发出去：检查代理是否在运行（例如 userspace tailscaled 的 SOCKS5 端口）。|cannot reach the local proxy $PROXY (curl $rc); the request never left this machine: check the proxy is running (e.g. the SOCKS5 port of a userspace tailscaled).»" >&2; exit 3 ;; esac; fi
       remote_probe; echo "vscreen: «连不上手机上的 Agent-VScreen（$URL，curl $rc）。$(remote_why)|cannot reach Agent-VScreen on the phone ($URL, curl $rc). $(remote_why en)»" >&2 ;;
  esac
  exit 3
fi
code=$(http_status "$tmp/h")
if [ "$code" = "404" ]; then
  echo "vscreen: «这台手机上的 Agent-VScreen 太旧（没有 /v2）：请用户更新 App。|Agent-VScreen on this phone is too old (no /v2): ask the user to update the app.»" >&2; exit 3
fi
if [ "$code" != "200" ]; then
  case "$code" in
    401) echo "vscreen: «令牌没有通过：在 Agent-VScreen 里复制接入的话重新执行一遍（会更新 $CONF_DIR/env 里的 VSCREEN_TOKEN），或设置环境变量 VSCREEN_TOKEN。详情：|the token was not accepted: copy the connect message in Agent-VScreen and run it again (it updates VSCREEN_TOKEN in $CONF_DIR/env), or set the VSCREEN_TOKEN environment variable. Details:»" >&2 ;;
    *) echo "vscreen: «请求被拒绝（HTTP $code）：|the request was refused (HTTP $code):»" >&2 ;;
  esac
  cat "$tmp/b" >&2; echo >&2
  [ -n "$NOSIGN" ] && echo "vscreen: «这台机器没有 sha256sum / shasum / openssl，请求没法签名；从其它设备连接时需要其中一个。|this machine has no sha256sum / shasum / openssl, so requests cannot be signed; one of them is needed to connect from another device.»" >&2
  exit 3
fi
# Version parity: the app serves the matching client; when the app was updated, this script replaces itself once.
# The new copy is fetched signed and its proof checked: an unsigned or altered copy is never installed.
srv=$(tr -d '\r' < "$tmp/h" | sed -n 's/^[Xx]-[Vv][Ss]creen-[Vv]ersion: *//p' | head -n1)
if [ -n "$srv" ] && [ "$srv" != "$CLI_VERSION" ] && [ -z "$VSCREEN_NO_UPDATE" ]; then
  self=$(command -v "$0" 2>/dev/null || echo "$0")
  if [ -n "$NOSIGN" ]; then
    echo "«（App 已更新到 $srv，但这台机器不能签名校验，命令行没有自动更新：装 sha256sum / openssl，或重新执行接入命令）|(the app was updated to $srv, but this machine cannot verify signatures, so the CLI did not update itself: install sha256sum / openssl, or run the connect command again)»" >&2
  elif [ -w "$self" ] && [ -w "$(dirname "$self")" ] && req GET "/v2/cli" "$tmp/empty" "$tmp/h2" "$tmp/new" && [ "$(http_status "$tmp/h2")" = 200 ] && grep -q "^CLI_VERSION=\"$srv\"" "$tmp/new"; then
    # A new file moved over the old one: this running copy keeps reading the old file safely.
    cp "$tmp/new" "$self.new.$$" && chmod +x "$self.new.$$" && mv -f "$self.new.$$" "$self" &&
      echo "«（vscreen 命令行已随 App 更新到 $srv）|(the vscreen CLI was updated with the app to $srv)»" >&2
    skill_sync
  fi
fi
exitc=$(tr -d '\r' < "$tmp/h" | sed -n 's/^[Xx]-[Vv][Ss]creen-[Ee]xit: *//p' | head -n1)
imgs=$(tr -d '\r' < "$tmp/h" | sed -n 's/^[Xx]-[Vv][Ss]creen-[Ii]mages: *//p' | head -n1)
if mkdir -p "$SHOT_DIR" 2>/dev/null; then
  if [ -n "$imgs" ] && [ "$VSCREEN_SHOTS" != "none" ]; then
    shot_path=$(printf '%s' "$SHOT_DIR" | sed 's/[\\&|]/\\&/g')
    while [ -n "$imgs" ]; do
      n=${imgs%%,*}
      case "$imgs" in *,*) imgs=${imgs#*,} ;; *) imgs= ;; esac
      case "$n" in vscreen_?*.jpg) ;; *) continue ;; esac
      case "${n%.jpg}" in *[!A-Za-z0-9_-]*) continue ;; esac
      if req GET "/v2/shot/$n" "$tmp/empty" "$tmp/h3" "$tmp/shot" && [ "$(http_status "$tmp/h3")" = 200 ] && [ -s "$tmp/shot" ]; then
        mv -f "$tmp/shot" "$SHOT_DIR/$n" &&
          sed "s|http[s]*://[^ ]*/v2/shot/${n%.jpg}\\.jpg|$shot_path/$n|g" "$tmp/b" > "$tmp/b2" && mv "$tmp/b2" "$tmp/b"
      fi
    done
  fi
  # Never overwrite another session's last output, nor expose a partially-written file.
  if last=$(mktemp "$SHOT_DIR/.last.XXXXXX"); then
    if ! cp "$tmp/b" "$last" || ! mv -f "$last" "$SHOT_DIR/last.txt"; then rm -f "$last"; fi
  fi
  case "$1" in
    # An HTTP 200 can carry a business failure. Only explicit success may remove this session's pictures.
    done|release) [ "$exitc" != "0" ] || rm -f "$SHOT_DIR"/vscreen_*.jpg 2>/dev/null ;;
    *) keep=${VSCREEN_SHOT_KEEP:-40}
       case "$keep" in *[!0-9]*|??????????*) keep=40 ;; esac
       # Strip leading zeroes: some POSIX shells interpret them as octal in arithmetic.
       keep=$(printf '%s' "$keep" | sed 's/^0*//')
       # shellcheck disable=SC2012
       ls -1t "$SHOT_DIR"/vscreen_*.jpg 2>/dev/null | tail -n +"$((${keep:-0} + 1))" | while IFS= read -r f; do rm -f "$f"; done ;;
  esac
fi
cat "$tmp/b"
exit "${exitc:-0}"
