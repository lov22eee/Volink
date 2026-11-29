#!/bin/bash
# 지난 활동 다시 모집 시연용 (2026-11-29). Run on the server from /opt/volink:
#   sudo bash scripts/aws/demo-past.sh '<모집자 이메일>' '<모집자 비밀번호>' '[며칠 전]' '[장소 검색어]'
# One finished post by the organizer: "동네 공원 화단 가꾸기" (환경, 2시간, 준비물 장갑·모자·물, 처음 환영·자동 승인),
#   held [며칠 전] days ago (default 7) 10:00~12:00 and marked FINISHED, so 새 활동 만들기 › 지난 활동 다시 모집 lists it
#   first and opening it fills the one-page form with everything but the date. Nobody is signed in to it.
# Place: the first Kakao result of [장소 검색어] (default: 창동 화이트365 → 화이트365 → 창동 623-6).
# A post must start 24 h ahead, so it is made 2 days later and moved into the past here in the database.
set -euo pipefail
cd "$(dirname "$0")/../.."
H_EMAIL="${1:-}"; H_PASS="${2:-}"; AGO="${3:-7}"; WHERE="${4:-}"
if [ -z "$H_EMAIL" ] || [ -z "$H_PASS" ]; then
  echo "사용법: sudo bash scripts/aws/demo-past.sh '<모집자 이메일>' '<모집자 비밀번호>' '[며칠 전]' '[장소 검색어]'" >&2; exit 1
fi
[[ "$AGO" =~ ^[1-9][0-9]?$ ]] || { echo "며칠 전은 1~99 숫자로 넣어 주세요 (예: 7)." >&2; exit 1; }
API=http://127.0.0.1:8080
set -a; . ./.env; set +a
sql() { docker compose exec -T -e MYSQL_PWD="$MYSQL_PASSWORD" db mysql --default-character-set=utf8mb4 -u "$MYSQL_USER" "$MYSQL_DATABASE" -N -e "$1"; }
json() { python3 -c "import json,sys
try: print(json.load(sys.stdin).get('$1',''))
except Exception: print('')"; }
call() { # method path body [token]
  local auth=()
  [ -n "${4:-}" ] && auth=(-H "Authorization: Bearer $4")
  curl -s -X "$1" "$API$2" -H 'Content-Type: application/json' "${auth[@]}" -d "$3"
}
login() { call POST /api/auth/login "{\"email\":\"$1\",\"password\":\"$2\"}" | json accessToken; }

LATER=$(TZ=Asia/Seoul date -d '+2 day' +%F)
PAST=$(TZ=Asia/Seoul date -d "-$AGO day" +%F)

echo "1) 모집자 로그인"
H=$(login "$H_EMAIL" "$H_PASS")
[ -n "$H" ] || { echo "모집자 계정으로 로그인하지 못했어요. 이메일과 비밀번호를 확인해 주세요." >&2; exit 1; }

echo "2) 장소"
place() { curl -s -G "$API/api/places/search" --data-urlencode "query=$1" | python3 -c "import json,sys
try:
  items=json.load(sys.stdin).get('items') or []
  it=items[0]
  sys.stderr.write('   %s · %s · %s, %s\\n' % (it.get('name'), it.get('address') or it.get('area') or '', it.get('latitude'), it.get('longitude')))
  print('\"place\":'+json.dumps(it, ensure_ascii=False) if it.get('token') else '\"placeId\":%d' % (it.get('placeId') or it['id']))
except Exception: print('')"; }
PLACE_JSON=""
if [ -n "$WHERE" ]; then QUERIES=("$WHERE"); else QUERIES=("창동 화이트365" "화이트365" "창동 623-6"); fi
for q in "${QUERIES[@]}"; do
  PLACE_JSON=$(place "$q")
  [ -n "$PLACE_JSON" ] && { echo "   검색어: $q"; break; }
done
[ -n "$PLACE_JSON" ] || { echo "장소를 찾지 못했어요. 네 번째 칸에 다른 검색어를 넣어 다시 실행해 주세요." >&2; exit 1; }

echo "3) 지난 모집글"
B=$(call POST /api/activities "{\"activityType\":\"GENERAL\",\"title\":\"동네 공원 화단 가꾸기\",\"category\":\"환경\",$PLACE_JSON,\"meetingPoint\":\"화이트365 앞\",\"date\":\"$LATER\",\"time\":\"10:00\",\"capacity\":4,\"durationMinutes\":120,\"description\":\"동네 공원 화단의 잡초를 뽑고 꽃에 물을 줘요. 장갑은 나눠 드려요. 편한 옷차림으로 오세요.\",\"supplies\":[{\"name\":\"장갑\",\"provided\":false},{\"name\":\"모자\",\"provided\":false},{\"name\":\"물\",\"provided\":false}],\"safetyConfirmed\":true,\"difficulty\":\"EASY\",\"placeKind\":\"OUTDOOR\",\"newcomerOk\":true,\"autoApprove\":true,\"youthOk\":true}" "$H" | json id)
[ -n "$B" ] || { echo "모집글을 만들지 못했어요." >&2; exit 1; }
sql "UPDATE activities SET status = 'FINISHED', starts_at = '$PAST 10:00:00', ends_at = '$PAST 12:00:00' WHERE id = $B"

echo
echo "완료"
sql "SELECT CONCAT('   ', id, ' · ', title, ' · ', status, ' · ', starts_at, ' ~ ', TIME(ends_at)) FROM activities WHERE id = $B"
echo "   모집자 폰: 만들기 → 새 활동 만들기 → 지난 활동 다시 모집에서 이 글을 누르면 날짜만 고르면 돼요."
