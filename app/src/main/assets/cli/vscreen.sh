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
#   VSCREEN_URL      required with a code; otherwise defaults to http://127.0.0.1:@@PORT@@
#   VSCREEN_TOKEN    the access token shown in the app
#   VSCREEN_PIN      the phone's own key (sha256//…), the only one accepted at an https address of the local network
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
# Check before loading any saved settings. A code belongs only to the address supplied with it.
if [ "$1" = install ] && { [ -n "$VSCREEN_CODE" ] || [ "${2#avc_}" != "$2" ]; } && [ -z "$VSCREEN_URL" ]; then
  echo '«接入码未发送。请从接入页复制包含 VSCREEN_URL 的完整接入消息。|Code not sent. Copy the whole setup message including VSCREEN_URL from Connect.»' >&2
  exit 2
fi
umask 077
CONF_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/agent-vscreen"
# The file holds the same names as the environment (VSCREEN_URL / VSCREEN_TOKEN); a variable already set wins.
# It is read line by line, not sourced, so it can never override what the caller set. Old *_SAVED names still work.
# Starting a program costs 5 to 10 ms on a phone, and every command runs this script: what the shell can do by itself is
# done by itself (2.1.1: 65 programs a command, 0.3 s, down to about 15).
C_URL=; C_TOKEN=; C_PROXY=; C_PIN=
if [ -f "$CONF_DIR/env" ]; then
  while IFS= read -r _l || [ -n "$_l" ]; do
    case "$_l" in
      VSCREEN_URL=*|VSCREEN_URL_SAVED=*) [ -n "$C_URL" ] || C_URL=${_l#*=} ;;
      VSCREEN_TOKEN=*|VSCREEN_TOKEN_SAVED=*) [ -n "$C_TOKEN" ] || C_TOKEN=${_l#*=} ;;
      VSCREEN_PROXY=*|VSCREEN_PROXY_SAVED=*) [ -n "$C_PROXY" ] || C_PROXY=${_l#*=} ;;
      VSCREEN_PIN=*) [ -n "$C_PIN" ] || C_PIN=${_l#*=} ;;
    esac
  done < "$CONF_DIR/env"
fi
URL="${VSCREEN_URL:-$C_URL}"; URL="${URL:-http://127.0.0.1:$CLI_PORT}"
BASE_URL="$URL"
TOKEN="${VSCREEN_TOKEN:-$C_TOKEN}"
SESSION="${VSCREEN_SESSION:-default}"
SHOT_ROOT="${VSCREEN_SHOT_DIR:-${TMPDIR:-/tmp}/vscreen-shots}"

# 1.3: only the phone itself (127.0.0.1 / localhost) skips proxies. A remote phone is reached the way this machine
# reaches anything (http_proxy / no_proxy), or through VSCREEN_PROXY; before, every proxy was ignored and callers that
# can only get out through one (a cloud container, a company network) could not connect.
PROXY="${VSCREEN_PROXY:-$C_PROXY}"
PIN="${VSCREEN_PIN:-$C_PIN}"
case "$URL" in
  http://127.0.0.1:*|http://localhost:*|http://\[::1\]:*) via() { curl --noproxy '*' "$@"; } ;;
  # 1.3 beta8: VSCREEN_PROXY wins over no_proxy (a container's no_proxy often lists 100.64.0.0/10, which made curl
  # skip the proxy and fail at once).
  *) if [ -n "$PROXY" ]; then via() { curl --noproxy '' --proxy "$PROXY" "$@"; }; else via() { curl "$@"; }; fi ;;
esac
# In a local network the phone encrypts with a key of its own. No authority vouches for it (-k); the pin, which came with
# the setup message or in a signed reply, lets in that key and no other. Without a pin curl refuses such an address.
c() {
  case "$PIN:$*" in sha256//*https://[0-9]*) via -k --pinnedpubkey "$PIN" "$@" ;; *) via "$@" ;; esac
}

# ── signing ──────────────────────────────────────────────────────────────────────────────────────────────────────
# K = sha256hex(token secret). A request carries the token's id, the time, a random nonce and
# sha256hex(K \n time \n nonce \n METHOD \n target \n sha256hex(body) \n K): the app can check who sent it and that
# nothing was changed, and the token never travels. The reply carries X-VScreen-Proof, checked the same way.
if command -v sha256sum >/dev/null 2>&1; then sha() { _s=$(sha256sum) && printf '%s' "${_s%% *}"; }
elif command -v shasum >/dev/null 2>&1; then sha() { _s=$(shasum -a 256) && printf '%s' "${_s%% *}"; }
elif command -v openssl >/dev/null 2>&1; then sha() { _s=$(openssl dgst -sha256) && printf '%s' "${_s##*[= ]}"; }
else sha() { return 1; }; NOSIGN=1; fi
key_for_token() {
case "$TOKEN" in
  avs_*_*) SECRET=${TOKEN#avs_}; KID=${SECRET%%_*}; SECRET=${SECRET#*_} ;;
  *) KID=main; SECRET="$TOKEN" ;;
esac
K=
[ -z "$NOSIGN" ] && K=$(printf '%s' "$SECRET" | sha)
}
key_for_token
hex() { od -An -v -tx1 | tr -d ' \n'; }
# take N: N fresh random bytes as hex, in $R. One read of /dev/urandom serves the whole command.
POOL=
take() {
  if [ "${#POOL}" -lt $(($1 * 2)) ]; then
    POOL=; for _x in $(od -An -v -N64 -tx1 /dev/urandom); do POOL=$POOL$_x; done
  fi
  R=; _i2=0
  while [ $_i2 -lt "$1" ]; do _r=${POOL#??}; R=$R${POOL%"$_r"}; POOL=$_r; _i2=$((_i2 + 1)); done
}

# Use the configured endpoint (not the discovered fallback port) so the directory is stable across reconnects.
# Never put the credential or a caller-controlled path component in filenames. Unsigned clients fall back to
# an exact encoding of the non-secret endpoint/key id/session tuple, split below the filename length limit.
case "$SESSION" in
  default) ;;
  *) SESSION=$(printf '%s' "$SESSION" | LC_ALL=C tr -c 'A-Za-z0-9_.:-' '_' | cut -c1-64) ;;
esac
shot_key=
if [ -z "$NOSIGN" ] && [ -n "$K" ]; then
  # A phone elsewhere changes its address with its network; the token names it.
  case "$BASE_URL" in http://127.0.0.1:*|http://localhost:*) _sk=$BASE_URL ;; *) _sk=remote ;; esac
  shot_key=$(printf '%s\000%s\000%s\000%s' "$_sk" "$KID" "$SESSION" "$K" | sha)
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
# The number after "pid": in $1, in $P.
pid_in() { P=; case "$1" in *'"pid":'[0-9]*) P=${1#*\"pid\":}; P=${P%%[!0-9]*} ;; esac; }
find_port() {
  port_proven=; port_seen=; app_pid=; primary_error=
  [ -n "$NOSIGN" ] || [ -z "$TOKEN" ] && return 0
  case "$URL" in http://127.0.0.1:*|http://localhost:*) ;; *) return 0 ;; esac
  _b=${URL%:*}; _p0=${URL##*:}; _p0=${_p0%%/*}
  case "$_p0" in ''|*[!0-9]*) return 0 ;; esac
  take 8; _n=$R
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
        URL="$_b:$_p"; port_proven=1; pid_in "$_r"; app_pid=$P; return 0 ;;
      esac
    fi
    [ "$1" != "all" ] && [ $_rc -eq 28 ] && [ $_i -eq 1 ] && return 0
  done
  return 0
}

# The reply headers in file $1: $H_STATUS, $H_PROOF, $H_VERSION, $H_EXIT, $H_IMAGES, $H_WAYS. curl may receive an interim response
# or a proxy CONNECT response before the app's: the last one counts for the status, the first for the others.
CR=$(printf '\r')
read_head() {
  H_STATUS=; H_PROOF=; H_VERSION=; H_EXIT=; H_IMAGES=; H_WAYS=
  [ -f "$1" ] || return 0
  while IFS= read -r _l || [ -n "$_l" ]; do
    _l=${_l%"$CR"}
    case "$_l" in
      HTTP/[0-9]*' '*) H_STATUS=${_l#* }; H_STATUS=${H_STATUS%% *} ;;
      [Xx]-[Vv][Ss]creen-*:*)
        _v=${_l#*:}; while :; do case "$_v" in ' '*) _v=${_v# } ;; *) break ;; esac; done
        case "$_l" in
          [Xx]-[Vv][Ss]creen-[Pp]roof:*) [ -n "$H_PROOF" ] || H_PROOF=$_v ;;
          [Xx]-[Vv][Ss]creen-[Vv]ersion:*) [ -n "$H_VERSION" ] || H_VERSION=$_v ;;
          [Xx]-[Vv][Ss]creen-[Ee]xit:*) [ -n "$H_EXIT" ] || H_EXIT=$_v ;;
          [Xx]-[Vv][Ss]creen-[Ii]mages:*) [ -n "$H_IMAGES" ] || H_IMAGES=$_v ;;
          [Xx]-[Vv][Ss]creen-[Ww]ays:*) [ -n "$H_WAYS" ] || H_WAYS=$_v ;;
        esac ;;
    esac
  done < "$1"
}
http_status() { read_head "$1"; printf '%s' "$H_STATUS"; }
NOTHING=e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 # sha256 of an empty body

# req METHOD TARGET BODYFILE HEADERFILE OUTFILE [curl args…]: one request, signed when possible. Returns curl's status;
# 90 when the reply's proof is wrong.
req() {
  m="$1"; t="$2"; bf="$3"; hf="$4"; of="$5"; shift 5
  if [ -n "$NOSIGN" ]; then
    if [ "$m" = "GET" ]; then c -sS -H "X-VScreen-Client: cli" -D "$hf" -o "$of" -H "Authorization: Bearer $TOKEN" "$@" "$URL$t"
    else c -sS -H "X-VScreen-Client: cli" -X "$m" -D "$hf" -o "$of" -H "Authorization: Bearer $TOKEN" --data-binary "@$bf" "$@" "$URL$t"; fi
    return $?
  fi
  ts=$(date +%s); take 12; nonce=$R
  if [ -s "$bf" ]; then bh=$(sha < "$bf"); else bh=$NOTHING; fi
  sig=$(printf '%s\n%s\n%s\n%s\n%s\n%s\n%s' "$K" "$ts" "$nonce" "$m" "$t" "$bh" "$K" | sha)
  if [ "$m" = "GET" ]; then
    c -sS -H "X-VScreen-Client: cli" -D "$hf" -o "$of" -H "X-VScreen-Key: $KID" -H "X-VScreen-Time: $ts" -H "X-VScreen-Nonce: $nonce" -H "X-VScreen-Sign: $sig" "$@" "$URL$t"
  else
    c -sS -H "X-VScreen-Client: cli" -X "$m" -D "$hf" -o "$of" -H "X-VScreen-Key: $KID" -H "X-VScreen-Time: $ts" -H "X-VScreen-Nonce: $nonce" -H "X-VScreen-Sign: $sig" --data-binary "@$bf" "$@" "$URL$t"
  fi
  rq=$?; [ $rq -ne 0 ] && return $rq
  read_head "$hf"; got=$H_PROOF; st=$H_STATUS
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

# 1.3 beta4: why a remote phone does not answer, as precisely as this machine can tell. With the tailscale command
# here, a Tailscale ping separates "the phone's node is offline" (service off or paused, phone offline, login needed)
# from "the node is up but the app does not answer". Either way the user gets the one place to look.
remote_probe() {
  _rh=$(printf '%s' "$URL" | sed 's#^[a-z]*://##; s#[:/].*##'); _rv=
  case "$_rh" in 10.*|192.168.*|172.1[6-9].*|172.2[0-9].*|172.3[01].*) _rv=lan; return 0 ;; esac
  if command -v tailscale >/dev/null 2>&1; then
    # Only a ping that went out and got nothing back says "offline"; a tailscale command that cannot reach its own
    # daemon (userspace or another socket) knows nothing about the phone.
    _ro=$(tailscale ping -c 1 --timeout 3s "$_rh" 2>&1); case "$_ro" in *pong*) _rv=up ;; *"timed out"*|*"no reply"*|*offline*) _rv=down ;; esac
  fi
}
remote_why() {
  case $_rv in
    up) echo "The phone is online in Tailscale, but Agent-VScreen did not answer: the app may be frozen or restarting, or the privileged service may need a moment. Ask the user to open Agent-VScreen." ;;
    down) echo "The phone's Tailscale node is offline. Usually a setting or state rather than a fault: the service is Off, or it is On demand without remote wake enabled under Settings > General > Running & close behavior (or the privileged service is not ready, the phone is offline, or Tailscale needs signing in again). Ask the user to check the top of Agent-VScreen's home page and Running & close behavior." ;;
    closed) echo "Usually a setting or state rather than a fault: the service is Off, or the app is asleep and could not be woken. Ask the user to check Agent-VScreen's home page and Running & close behavior." ;;
    lan) echo "The phone did not answer at its local address. This device and the phone are probably in different networks: both have to be on the same Wi-Fi, or this device on the phone's hotspot; no VPN and no Tailscale is needed. It is also possible that the service is Off." ;;
    *) echo "The phone did not answer. Usually a setting or state rather than a fault: the service is Off, or it is On demand without the matching remote wake toggle enabled under Settings > General > Running & close behavior (or the privileged service is not ready, the phone is offline, Tailscale signed out, or the OS froze the app). Ask the user to check Agent-VScreen's home page and Running & close behavior." ;;
  esac
}

# ── a phone that changes its network ───────────────────────────────────────────────────────────────────────────────
# The phone says where else it can be reached in a signed reply; the list is kept in $CONF_DIR/ways: "<token id> <hash> <pin>",
# then "<address> <network>" per line, the current ones first. Only these and the gateway are tried, never a range. When none of them
# is the phone, the network is asked once, in one signed question only the phone answers (shout).
# No command goes to another device before it has proved itself: /v2/ping?q=<sha256hex(K \n nonce \n ask \n K)>&n=<nonce>
# names no token to whoever has the address now, and answers
#   you  = sha256hex(K \n nonce \n ping \n K)               it holds this token
#   here = sha256hex(K \n nonce \n here \n <address> \n K)  and it was asked at this address, so nobody passed it on.
# An address the phone has named itself must give "here"; one the user set (a name, a forwarded port) may be known to
# the phone by another address, there "you" is enough.
WAYS_FILE="$CONF_DIR/ways"
PQ=
is_local() { case "$1" in http://127.0.0.1:*|http://localhost:*) return 0 ;; esac; return 1; }
# An address the phone may be looked for at: digits and a port. In a local network it speaks nothing but https.
plain_url() {
  case "$1" in http://10.*|http://192.168.*|http://172.1[6-9].*|http://172.2[0-9].*|http://172.3[01].*) return 1 ;; http://*|https://*) _pu=${1#*://} ;; *) return 1 ;; esac
  case "$_pu" in *[!0-9.:]*|*:*:*|*:) return 1 ;; [0-9]*.[0-9]*.[0-9]*.[0-9]*:[0-9]*) return 0 ;; esac
  return 1
}
load_ways() {
  WAYS_HASH=; WAY_LIST=
  [ -f "$WAYS_FILE" ] || return 0
  _lw=
  while read -r _u _k _x; do
    if [ -z "$_lw" ]; then [ "$_u" = "$KID" ] || return 0; WAYS_HASH=$_k; _lw=1; [ -n "$VSCREEN_PIN" ] || [ -z "$_x" ] || PIN=$_x; continue; fi
    plain_url "$_u" || continue
    WAY_LIST="$WAY_LIST$_u $_k
"
  done < "$WAYS_FILE"
}
# The network of address $1 in the list, in $NET; fails when the phone has not named it.
way_net() {
  NET=
  while read -r _u _k; do [ "$_u" != "$1" ] || { NET=$_k; return 0; }; done <<EOF
$WAY_LIST
EOF
  return 1
}
# One question for the whole command, asked with the nonce in $PN.
question() { take 8; PN=$R; PQ="?q=$(printf '%s\n%s\nask\n%s' "$K" "$PN" "$K" | sha)&n=$PN"; }
ask_ping() { c -s --connect-timeout "$3" -m 8 -o "$2" "$1/v2/ping$PQ" >/dev/null 2>&1 </dev/null; }
# proves URL REPLYFILE [strict]
proves() {
  [ -s "$2" ] || return 1
  _pr=$(cat "$2"); _ph=${1#*://}; _ph=${_ph%%/*}; _ph=${_ph%:*}
  _pw=$(printf '%s\n%s\nhere\n%s\n%s' "$K" "$PN" "$_ph" "$K" | sha)
  case "$_pr" in *"\"here\":\"$_pw\""*) return 0 ;; esac
  [ -z "$3" ] || return 1
  _pw=$(printf '%s\n%s\nping\n%s' "$K" "$PN" "$K" | sha)
  case "$_pr" in *"\"you\":\"$_pw\""*) return 0 ;; esac
  return 1
}
# The address is the saved one from now on, unless the caller sets it.
save_url() {
  [ -z "$VSCREEN_URL" ] && [ -n "$C_URL" ] && [ "$TOKEN" = "$C_TOKEN" ] || return 1
  stage_env=$(mktemp "$CONF_DIR/.env.XXXXXX") || return 1
  { printf 'VSCREEN_URL=%s\nVSCREEN_TOKEN=%s\n' "$1" "$TOKEN" && { [ -z "$C_PROXY" ] || printf 'VSCREEN_PROXY=%s\n' "$C_PROXY"; } &&
    { [ -z "$PIN" ] || printf 'VSCREEN_PIN=%s\n' "$PIN"; }; } > "$stage_env" &&
    mv -f "$stage_env" "$CONF_DIR/env" && stage_env= && C_URL=$1
}
add_way() {
  plain_url "$1" && [ "$_wc" -lt 8 ] || return 0
  case "
$_wl" in *"
$1 "*) return 0 ;; esac
  case "$2" in lan|tailscale) _wk=$2 ;; *) _wk=other ;; esac
  _wl="$_wl$1 $_wk
"; _wc=$((_wc + 1))
}
# Fetch the list, signed, in place of the old one. It is for the phone to say where it may be looked for: a network the
# user has closed there is not in it. The key the phone shows in a local network comes with it, so a client that was set up
# over Tailscale can tell the phone there too.
sync_ways() {
  [ -z "$NOSIGN" ] && [ -d "$CONF_DIR" ] && ! is_local "$URL" || return 0
  req GET /v2/ways "$tmp/empty" "$tmp/w.h" "$tmp/w.b" --connect-timeout 5 -m 8 2>/dev/null && [ "$(http_status "$tmp/w.h")" = 200 ] || return 0
  _wl=; _wc=0; _wh=; _wp=
  while read -r _u _k _x; do
    case "$_u" in ways) case "$_k" in *[!0-9a-f]*) ;; *) _wh=$_k ;; esac; case "$_x" in *[!A-Za-z0-9+/=]*) ;; sha256//?*) _wp=$_x ;; esac ;; *) add_way "$_u" "$_k" ;; esac
  done < "$tmp/w.b"
  _wf=$(mktemp "$CONF_DIR/.ways.XXXXXX") || return 0
  { printf '%s %s %s\n%s' "$KID" "$_wh" "$_wp" "$_wl" > "$_wf" && mv -f "$_wf" "$WAYS_FILE"; } 2>/dev/null || rm -f "$_wf"
}
# ask_all TIMEOUT [NETWORK]: ask every address of $ASK (one per line) at once; replies in $tmp/way.<line>. Ends with the
# first that proves itself (of that network, when one is named), not with the last that stays silent.
ask_all() {
  _ai=0; _pids=
  while read -r _u _k; do
    _ai=$((_ai + 1)); rm -f "$tmp/way.$_ai"
    [ -n "$_u" ] && [ "$_u" != "$URL" ] || continue
    ask_ping "$_u" "$tmp/way.$_ai" "$1" & _pids="$_pids $!"
  done <<EOF
$ASK
EOF
  _an=0
  while [ -n "$_pids" ]; do
    # The network used before has the first word, not the last.
    _an=$((_an + 1)); [ $_an -lt 12 ] || set -- "$1"
    _left=; for _p in $_pids; do ! kill -0 "$_p" 2>/dev/null || _left="$_left $_p"; done; _pids=$_left
    pick "$2" && break
    [ -z "$_pids" ] || sleep 0.1 2>/dev/null || sleep 1
  done
  # shellcheck disable=SC2086
  [ -z "$_pids" ] || kill $_pids 2>/dev/null
  wait
}
# Ask the local networks this machine is in where the phone is: a signed question to a multicast group. curl can send one
# as a TFTP request, and takes the answer from whoever gives it. Addresses the phone has vouched for go to $ASK.
shout() {
  ASK=
  case "$(curl -V 2>/dev/null)" in *tftp*) ;; *) return 1 ;; esac
  _ts=$(date +%s); take 12; _sn=$R
  _sq="tftp://239.255.76.86:18766/avs1.$_ts.$_sn.$(printf '%s\n%s\n%s\nfind\n%s' "$K" "$_ts" "$_sn" "$K" | sha)"
  _si=0
  for _via in $(gateways | while read -r _g _i; do printf '%s\n' "$_i"; done | sort -u); do
    _si=$((_si + 1)); rm -f "$tmp/heard.$_si"
    curl -s --noproxy '*' --tftp-no-options --interface "$_via" -m 3 -o "$tmp/heard.$_si" "$_sq" >/dev/null 2>&1 </dev/null &
  done
  wait
  while [ $_si -gt 0 ]; do
    if [ -s "$tmp/heard.$_si" ] && read -r _sp _su _x < "$tmp/heard.$_si" && plain_url "$_su" &&
       [ "$_sp" = "$(printf '%s\n%s\nfound\n%s\n%s' "$K" "$_sn" "$_su" "$K" | sha)" ]; then
      ASK="$ASK$_su lan
"
    fi
    _si=$((_si - 1))
  done
  [ -n "$ASK" ]
}
# This machine's default gateways, one per line, with the interface or address they are reached by. On the phone's own hotspot the gateway is the phone, at an address that
# is new each time the hotspot starts.
gateways() {
  if command -v route.exe >/dev/null 2>&1; then
    route.exe print -4 0.0.0.0 2>/dev/null </dev/null | tr -d '\r' | while read -r _d _m _g _i _x; do [ "$_d $_m" != "0.0.0.0 0.0.0.0" ] || printf '%s %s\n' "$_g" "$_i"; done
  elif [ -r /proc/net/route ]; then
    while read -r _i _d _g _x; do
      [ "$_d" = 00000000 ] && [ "$_g" != 00000000 ] || continue
      _g3=${_g%??}; _g2=${_g%????}
      printf '%d.%d.%d.%d %s\n' "0x${_g#??????}" "0x${_g3#????}" "0x${_g2#??}" "0x${_g%??????}" "$_i"
    done < /proc/net/route
  else
    route -n get default 2>/dev/null | { _g=; while read -r _k _v; do case "$_k" in gateway:) _g=$_v ;; interface:) [ -z "$_g" ] || printf '%s %s\n' "$_g" "$_v" ;; esac; done; }
  fi
}
# The first address of $ASK that proved itself, in $FOUND and $NET; only of network $1 when given.
pick() {
  _ai=0; FOUND=
  while read -r _u _k; do
    _ai=$((_ai + 1))
    [ -z "$1" ] || [ "$1" = "$_k" ] || continue
    if [ -s "$tmp/way.$_ai" ] && proves "$_u" "$tmp/way.$_ai" strict; then FOUND=$_u; NET=$_k; pid_in "$(cat "$tmp/way.$_ai")"; app_pid=$P; return 0; fi
  done <<EOF
$ASK
EOF
  return 1
}
# Before any command to another device. $1 = quiet: say nothing about a failure.
settle() {
  [ -z "$NOSIGN" ] && [ -n "$TOKEN" ] && ! is_local "$URL" || return 0
  load_ways; _known=; way_net "$URL" && _known=1; _was=$NET
  question
  # An address in a local network answers at once or not at all.
  _ct=5; [ "$_was" != lan ] || _ct=3
  ask_ping "$URL" "$tmp/way.0" $_ct; _src=$?
  if proves "$URL" "$tmp/way.0" $_known; then port_proven=1; pid_in "$(cat "$tmp/way.0")"; app_pid=$P; return 0; fi
  _said=; [ ! -s "$tmp/way.0" ] || _said=$(cat "$tmp/way.0")
  # An app from before the proof shows itself by the signed script.
  case "$_known:$_said" in :*'"app":"agent-vscreen"'*)
    if req GET /v2/cli "$tmp/empty" "$tmp/verify.h" "$tmp/verify.b" -m 15 2>/dev/null && [ "$(http_status "$tmp/verify.h")" = 200 ]; then port_proven=1; return 0; fi ;;
  esac
  ASK=; FOUND=; _lan=
  while read -r _u _k; do
    [ -n "$_u" ] && { [ "$_k" != lan ] || [ -n "$PIN" ]; } && ASK="$ASK$_u $_k
"
  done <<EOF
$WAY_LIST
EOF
  # Only for a phone that lets the local network in.
  case "$ASK" in *' lan
'*) _lan=1; for _gw in $(gateways | while read -r _g _i; do printf '%s\n' "$_g"; done); do
      way_net "https://$_gw:${URL##*:}" || ASK="${ASK}https://$_gw:${URL##*:} lan
"
    done ;;
  esac
  if [ -n "$ASK" ]; then
    ask_all 3 "$_was"; pick "$_was" || pick || { [ -n "$_lan" ] && shout && ask_all 3 && pick; }
    if [ -n "$FOUND" ]; then
      _old=$URL; URL=$FOUND; BASE_URL=$FOUND; port_proven=1
      if save_url "$URL"; then _sv=; else _sv=" «（未保存：地址由 VSCREEN_URL 指定）|(not saved: VSCREEN_URL sets the address)»"; fi
      echo "vscreen: «$_old 连不上，手机已改用 $URL（$NET），身份已验证。|$_old did not answer; the phone was found at $URL ($NET) and verified.»$_sv" >&2
      return 0
    fi
  fi
  [ -z "$1" ] || return 3
  _new="If the phone changed its network, ask the user for the new address (Agent-VScreen > Connect > Other devices > Local network > Update the agent's address) and run the vscreen move line it copies."
  case "$_said" in
    *'"app":"agent-vscreen"'*) echo "vscreen: BAD_TOKEN «$URL 上的设备没有证明自己是这台手机（令牌可能已移除，或该地址现在属于别的设备），命令没有发出。|the device at $URL did not prove to be the user's phone (the token was removed, or the address belongs to another device now); the command was not sent.» $_new" >&2 ;;
    *'"code":"'[A-Z]*)
      _sc=${_said#*\"code\":\"}; _sc=${_sc%%[!A-Z_]*}
      echo "vscreen: $_sc «$URL 拒绝了连接，命令没有发出。|$URL refused the connection; the command was not sent.» $_new" >&2 ;;
    ?*) echo "vscreen: NOT_READY «$URL 上应答的不是 Agent-VScreen，命令没有发出。|what answers at $URL is not Agent-VScreen; the command was not sent.» $_new" >&2 ;;
    *)
      case "$URL:$_src" in
        https:*:60|https:*:90) echo "vscreen: BAD_KEY «$URL 上应答的设备没有这台手机的密钥，命令没有发出。|what answers at $URL does not have the key of the user's phone; the command was not sent.» $_new" >&2; return 3 ;;
        https:*:2|https:*:4) echo "vscreen: «这台设备的 curl 不能核对手机的密钥（--pinnedpubkey），命令没有发出。请更新 curl。|curl on this device cannot check the phone's key (--pinnedpubkey); the command was not sent. Update curl.»" >&2; return 3 ;;
        https:*:35|https:*:52|https:*:56) _rv=closed; echo "vscreen: NOT_READY «$URL 接受了连接，但没有应答，命令没有发出。|$URL took the connection but did not answer; the command was not sent.» $(remote_why) $_new" >&2; return 3 ;;
      esac
      if [ -n "$PROXY" ]; then case $_src in 5|7|97)
        echo "vscreen: «连不上本机的代理 ${PROXY##*@}（curl $_src），请求没有发出去：检查代理是否在运行（例如 userspace tailscaled 的 SOCKS5 端口）。|cannot reach the local proxy ${PROXY##*@} (curl $_src); the request never left this machine: check the proxy is running (e.g. the SOCKS5 port of a userspace tailscaled).»" >&2; return 3 ;; esac; fi
      remote_probe; echo "vscreen: NOT_READY «连不上手机（$URL，curl $_src），命令没有发出。|could not reach the phone ($URL, curl $_src); the command was not sent.» $(remote_why) $_new" >&2 ;;
  esac
  return 3
}

# vscreen move <address>…: the phone's new address, as its message names it. It is saved only once the phone has proved itself there.
if [ "$1" = "move" ] && [ "$#" -ge 2 ]; then
  [ -n "$TOKEN" ] || { connect_text cli_connect_no_token >&2; exit 2; }
  [ -z "$NOSIGN" ] || { connect_text cli_connect_signing_needed >&2; exit 2; }
  shift; load_ways; ASK=
  for a in "$@"; do
    a=${a%/}; case "$a" in http://*|https://*) ;; 10.*|192.168.*|172.1[6-9].*|172.2[0-9].*|172.3[01].*) a="https://$a" ;; *) a="http://$a" ;; esac
    case "${a#*://}" in *:*) ;; *) a="$a:$CLI_PORT" ;; esac
    plain_url "$a" || { echo "vscreen: «不是手机地址：$a|not a phone address: $a»" >&2; exit 2; }
    ASK="$ASK$a -
"
  done
  _old=$URL; URL=; question; ask_all 5
  if pick; then
    URL=$FOUND; BASE_URL=$FOUND
    if save_url "$URL"; then echo "«已确认是这台手机，地址已更新为 $URL。|Verified: this is the user's phone. Its address is now $URL.»"
    else echo "«已确认是这台手机。地址由 VSCREEN_URL 指定，请改为 $URL。|Verified: this is the user's phone. VSCREEN_URL sets the address here: change it to $URL.»"; fi
    sync_ways; exit 0
  fi
  echo "vscreen: NOT_READY «这些地址上没有找到这台手机，仍使用 $_old。请确认这台设备与手机在同一网络；手机在复制消息后又换过网络时，请重新复制。|the user's phone was not found at these addresses; still using $_old. This device and the phone have to be on the same Wi-Fi, or this device on the phone's hotspot; only a 100.x address needs Tailscale here. If the phone joined another network after the message was copied, ask the user to copy it again.»" >&2
  exit 3
fi

if [ "$1" = "--check" ] && [ "$#" -eq 1 ]; then
  find_port all
  settle quiet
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
  [ -n "$code$tok" ] || { echo "«用法: VSCREEN_URL=<地址> VSCREEN_CODE=<接入码> sh -s -- install [--strict] [安装目录] 或 vscreen install [--strict] <令牌> [安装目录]|usage: VSCREEN_URL=<address> VSCREEN_CODE=<code> sh -s -- install [--strict] [dir] or vscreen install [--strict] <token> [dir]»" >&2; exit 2; }
  # There the phone takes signed requests only: found out before the code is used up.
  _lanurl=; case "$BASE_URL" in https://[0-9]*) _lanurl=1 ;; esac
  if [ -n "$NOSIGN" ] && [ -n "$strict$_lanurl" ]; then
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
    # Only to the address in the setup message: anything on this phone can claim to be Agent-VScreen on another port.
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
  # Over a network the script comes signed like everything else. On this phone the default install keeps support for older apps.
  if [ -n "$strict" ] || { [ -z "$NOSIGN" ] && ! is_local "$URL"; }; then
    req GET "/v2/cli?via=install" "$tmp/empty" "$tmp/cli.h" "$stage_bin" -m 15 2>/dev/null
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
    { [ -z "$PROXY" ] || printf 'VSCREEN_PROXY=%s\n' "$PROXY"; } &&
    { [ -z "$PIN" ] || printf 'VSCREEN_PIN=%s\n' "$PIN"; }) > "$stage_env" &&
    chmod 600 "$stage_env" || install_failed cli_connect_cannot_write_config
  mv -f "$stage_bin" "$dest/vscreen" || install_failed cli_connect_cannot_write_executable
  stage_bin=
  mv -f "$stage_env" "$CONF_DIR/env" || install_failed cli_connect_partial_install
  stage_env=
  cat "$tmp/check.text"
  echo "«已安装：$dest/vscreen（令牌已安全存进 $CONF_DIR/env）|Installed: $dest/vscreen (token saved safely in $CONF_DIR/env)»"
  load_ways; sync_ways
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
settle || exit $?

if [ "$1" = "events" ] && [ "$2" = "--raw" ]; then
  req GET "/v2/events?session=$SESSION&wait=${3:-0}" "$tmp/empty" "$tmp/h" "$tmp/b"; rc=$?
  if [ "$rc" -eq 0 ] && [ "$(http_status "$tmp/h")" != 200 ]; then rc=1; fi
  cat "$tmp/b" 2>/dev/null; echo; exit $rc
fi

# The arguments, one per line, hex-encoded: any text (quotes, newlines, any language) arrives exactly as given.
: > "$tmp/body"
for a in "$@"; do
  case "$a" in
    '') echo 00 ;;
    # Plain short words: the shell alone. Everything else, and any other language, byte by byte with od.
    *[!abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789\ .,:=#+_/@%*-]*) printf '%s' "$a" | hex; echo ;;
    *) if [ "${#a}" -gt 120 ]; then printf '%s' "$a" | hex
       else _a=$a; while [ -n "$_a" ]; do _r=${_a#?}; printf '%x' "'${_a%"$_r"}"; _a=$_r; done; fi
       echo ;;
  esac
done >> "$tmp/body"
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
    if c -sS -m "$to" -o "$tmp/ping2" "$URL/v2/ping$PQ" 2>/dev/null; then
      # An HTTP refusal (e.g. busy) is still a response; only an app ping can supply a PID.
      miss=0
      if grep -q '"app":"agent-vscreen"' "$tmp/ping2"; then
        pid_in "$(cat "$tmp/ping2")"; wp=$P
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
take 8; rid="c$$-$R"
target="/v2/run?format=text&session=$SESSION&request_id=$rid"
# It runs in a shell of its own: its nonce is taken here, or the next request would take the same one.
take 12; pn=$R
post() { POOL=$pn; req POST "$target" "$tmp/body" "$tmp/h" "$tmp/b" --connect-timeout 5 -H "Content-Type: application/x-vscreen-hex" -H "Accept: text/plain"; }
post & ppid=$!
watch_post "$ppid" </dev/null >/dev/null 2>&1 & wpid=$!
wait "$ppid"; rc=$?
# Its sleep ends by itself within a second and holds nothing open.
kill "$wpid" 2>/dev/null; wait "$wpid" 2>/dev/null
# The POST sets a connect timeout and no overall one, so curl 28 means the connection was never made: the command was
# not sent (2.0.4-beta7; it was reported as "may have executed" since beta2). Check this before $tmp/lost so a
# concurrent watch_post probe cannot relabel a never-connected POST as "stopped answering during the command".
if [ "$rc" -eq 28 ] && [ ! -s "$tmp/h" ]; then
  case "$URL" in
    http://127.0.0.1:*|http://localhost:*) echo "vscreen: NOT_READY «Agent-VScreen 5 秒内没有接受连接（$URL），命令没有发出：多半是系统把它冻结在后台了。请用户打开一次 Agent-VScreen。|Agent-VScreen did not accept the connection within 5 s ($URL); the command was not sent. The system most likely froze it in the background: ask the user to open Agent-VScreen once.»" >&2 ;;
    *) remote_probe; echo "vscreen: NOT_READY «5 秒内连不上手机（$URL），命令没有发出。$(remote_why)|could not reach the phone within 5 s ($URL); the command was not sent. $(remote_why en)»" >&2 ;;
  esac
  exit 3
fi
if [ -s "$tmp/lost" ] && [ "$rc" -ne 0 ]; then
  case "$(cat "$tmp/lost")" in
    restarted) echo "vscreen: APP_RESTARTED «执行时手机服务重启，结果未知，未重发。请核对收据或现场后再决定。|The app restarted during the command. Its outcome is unknown and the command was not resent. Check its receipt or the device before retrying.»" >&2 ;;
    *) remote_probe 2>/dev/null; echo "vscreen: NOT_READY «执行时手机停止应答，结果未知，未重发。|The phone stopped answering during the command. Its outcome is unknown and the command was not resent.» $(remote_why en)" >&2 ;;
  esac
  echo "request_id=$rid" >&2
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
         echo "vscreen: «连不上本机的代理 ${PROXY##*@}（curl $rc），请求没有发出去：检查代理是否在运行（例如 userspace tailscaled 的 SOCKS5 端口）。|cannot reach the local proxy ${PROXY##*@} (curl $rc); the request never left this machine: check the proxy is running (e.g. the SOCKS5 port of a userspace tailscaled).»" >&2; exit 3 ;; esac; fi
       remote_probe; echo "vscreen: «连不上手机上的 Agent-VScreen（$URL，curl $rc）。$(remote_why)|cannot reach Agent-VScreen on the phone ($URL, curl $rc). $(remote_why en)»" >&2 ;;
  esac
  exit 3
fi
read_head "$tmp/h"; code=$H_STATUS; srv=$H_VERSION; exitc=$H_EXIT; imgs=$H_IMAGES; ways=$H_WAYS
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
shown=
if [ -d "$SHOT_DIR" ] || mkdir -p "$SHOT_DIR" 2>/dev/null; then
  if [ -n "$imgs" ] && [ "$VSCREEN_SHOTS" != "none" ]; then
    shot_path=$(printf '%s' "$SHOT_DIR" | sed 's/[\\&|]/\\&/g')
    : > "$tmp/paths"
    while [ -n "$imgs" ]; do
      n=${imgs%%,*}
      case "$imgs" in *,*) imgs=${imgs#*,} ;; *) imgs= ;; esac
      case "$n" in vscreen_?*.jpg) ;; *) continue ;; esac
      case "${n%.jpg}" in *[!A-Za-z0-9_-]*) continue ;; esac
      if req GET "/v2/shot/$n" "$tmp/empty" "$tmp/h3" "$tmp/shot" && read_head "$tmp/h3" && [ "$H_STATUS" = 200 ] && [ -s "$tmp/shot" ]; then
        mv -f "$tmp/shot" "$SHOT_DIR/$n" && printf '%s\n' "s|http[s]*://[^ ]*/v2/shot/${n%.jpg}\\.jpg|$shot_path/$n|g" >> "$tmp/paths"
      fi
    done
    if [ -s "$tmp/paths" ]; then sed -f "$tmp/paths" "$tmp/b" > "$tmp/b2" && mv "$tmp/b2" "$tmp/b"; fi
  fi
  # Never overwrite another session's last output, nor expose a partially-written file.
  take 8; last="$SHOT_DIR/.last.$R"
  if tee "$last" < "$tmp/b"; then mv -f "$last" "$SHOT_DIR/last.txt" || rm -f "$last"; else rm -f "$last"; fi
  shown=1
  case "$1" in
    # An HTTP 200 can carry a business failure. Only explicit success may remove this session's ephemeral pictures;
    # keep taught lesson storyboards (vscreen_lesson_*.jpg) so agents can still inspect or forward them after done.
    done|release) if [ "$exitc" = "0" ]; then
        for f in "$SHOT_DIR"/vscreen_*.jpg; do
          case "$f" in "$SHOT_DIR"/vscreen_lesson_*.jpg) ;; *) [ ! -f "$f" ] || rm -f "$f" 2>/dev/null ;; esac
        done
      fi ;;
    # Only a reply that brought pictures can have made them too many.
    *) if [ -s "$tmp/paths" ]; then
       keep=${VSCREEN_SHOT_KEEP:-40}
       case "$keep" in *[!0-9]*|??????????*) keep=40 ;; esac
       # Strip leading zeroes: some POSIX shells interpret them as octal in arithmetic.
       while :; do case "$keep" in 0?*) keep=${keep#0} ;; *) break ;; esac; done
       # shellcheck disable=SC2012
       ls -1t "$SHOT_DIR"/vscreen_*.jpg 2>/dev/null | tail -n +"$((${keep:-0} + 1))" | while IFS= read -r f; do rm -f "$f"; done
       fi ;;
  esac
fi
[ -n "$shown" ] || cat "$tmp/b"
[ -z "$ways" ] || [ "$ways" = "$WAYS_HASH" ] || sync_ways
exit "${exitc:-0}"
