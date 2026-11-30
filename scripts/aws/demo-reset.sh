#!/bin/bash
# 마지막 시연 준비를 처음부터 (2026-11-30). Run on the server from /opt/volink:
#   sudo bash scripts/aws/demo-reset.sh '<모집자 이메일>' '<모집자 비밀번호>' '[장소 검색어]' '[날짜 YYYY-MM-DD]'
# 1) Every post of this organizer is deleted (status DELETED) and the applications on them are cancelled.
# 2) One finished post 7 days ago (지난 활동 다시 모집): demo-past.sh.
# 3) Three posts on [날짜] (default tomorrow) at 09:00 / 12:00 / 15:00 for 3 hours each, so whenever the talk comes one is
#    open: 정원 1, 자동 승인, 준비물, 만나는 곳 정문 앞, a 공지. [출석 시작] from 30 minutes before each start; 신청·합류·체크인
#    until 30 minutes before its end (08:30 ~ 17:30 covered without a gap). 15:00 starts before December's sunset (17:15).
# Place: the first Kakao result of [장소 검색어] (default: 경동대학교 메트로폴캠퍼스); 출석 needs the participant within 200 m.
# A post must start 24 h ahead, so each is made 2 days after [날짜] and moved to [날짜] here in the database.
set -euo pipefail
cd "$(dirname "$0")/../.."
H_EMAIL="${1:-}"; H_PASS="${2:-}"; WHERE="${3:-경동대학교 메트로폴캠퍼스}"; DAY="${4:-}"
if [ -z "$H_EMAIL" ] || [ -z "$H_PASS" ]; then
  echo "사용법: sudo bash scripts/aws/demo-reset.sh '<모집자 이메일>' '<모집자 비밀번호>' '[장소 검색어]' '[날짜 YYYY-MM-DD]'" >&2; exit 1
fi
[ -n "$DAY" ] || DAY=$(TZ=Asia/Seoul date -d '+1 day' +%F)
[[ "$DAY" =~ ^20[0-9]{2}-[01][0-9]-[0-3][0-9]$ ]] || { echo "날짜는 2026-12-01처럼 넣어 주세요." >&2; exit 1; }
LATER=$(date -d "$DAY +2 day" +%F)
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


echo "1) 이 모집자의 글 지우기"
sql "UPDATE participations p JOIN activities a ON a.id = p.activity_id JOIN users u ON u.id = a.organizer_id SET p.status = 'CANCELLED', p.wait_order = NULL, p.offer_expires_at = NULL WHERE u.email = '$H_EMAIL' AND a.status <> 'DELETED' AND p.status IN ('APPLIED', 'CONFIRMED', 'WAITLISTED', 'OFFERED', 'CHECKED_IN')"
sql "UPDATE activities a JOIN users u ON u.id = a.organizer_id SET a.status = 'DELETED' WHERE u.email = '$H_EMAIL' AND a.status <> 'DELETED'"

echo "2) 지난 활동 (다시 모집용)"
bash scripts/aws/demo-past.sh "$H_EMAIL" "$H_PASS" 7 "$WHERE" | sed 's/^/   /'

H=$(login "$H_EMAIL" "$H_PASS")
[ -n "$H" ] || { echo "모집자 계정으로 로그인하지 못했어요." >&2; exit 1; }
QUERIES=("$WHERE")
echo "   장소"
place() { curl -s -G "$API/api/places/search" --data-urlencode "query=$1" | python3 -c "import json,sys
try:
  items=json.load(sys.stdin).get('items') or []
  it=items[0]
  sys.stderr.write('   %s · %s · %s, %s\\n' % (it.get('name'), it.get('address') or it.get('area') or '', it.get('latitude'), it.get('longitude')))
  print('\"place\":'+json.dumps(it, ensure_ascii=False) if it.get('token') else '\"placeId\":%d' % (it.get('placeId') or it['id']))
except Exception: print('')"; }
PLACE_JSON=""
for q in "${QUERIES[@]}"; do
  PLACE_JSON=$(place "$q")
  [ -n "$PLACE_JSON" ] && { echo "   검색어: $q"; break; }
done
[ -n "$PLACE_JSON" ] || { echo "장소를 찾지 못했어요. 네 번째 칸에 다른 검색어를 넣어 다시 실행해 주세요." >&2; exit 1; }


echo "3) $DAY 모집글 3개"
post() { # time title description notice
  local id
  id=$(call POST /api/activities "{\"activityType\":\"GENERAL\",\"title\":\"$2\",\"category\":\"환경\",$PLACE_JSON,\"meetingPoint\":\"정문 앞\",\"date\":\"$LATER\",\"time\":\"$1\",\"capacity\":1,\"durationMinutes\":180,\"description\":\"$3\",\"supplies\":[{\"name\":\"장갑\",\"provided\":false},{\"name\":\"집게\",\"provided\":false},{\"name\":\"봉투\",\"provided\":false}],\"safetyConfirmed\":true,\"difficulty\":\"EASY\",\"placeKind\":\"OUTDOOR\",\"newcomerOk\":true,\"autoApprove\":true,\"youthOk\":true}" "$H" | json id)
  [ -n "$id" ] || { echo "   $1 글을 만들지 못했어요." >&2; return 1; }
  sql "UPDATE activities SET status = 'RECRUITING' WHERE id = $id AND status = 'DRAFT'"
  call POST "/api/activities/$id/notices" "{\"body\":\"$4\"}" "$H" >/dev/null
  local end; end=$(printf '%02d:00' $(( 10#${1%%:*} + 3 )))
  sql "UPDATE activities SET starts_at = '$DAY $1:00', ends_at = '$DAY $end:00' WHERE id = $id"
}
post "09:00" "옥정 산책로 쓰레기 줍기" "옥정 산책로를 천천히 걸으며 쓰레기를 함께 주워요. 집게와 봉투는 나눠 드려요. 처음 오셔도 괜찮아요." "정문 앞에서 모여요. 도착하면 모집자 화면의 출석 QR을 찍어 주세요."
post "12:00" "옥정 환경미화 모집합니다" "옥정 일대 길과 공원의 쓰레기를 함께 주워요. 집게와 봉투는 나눠 드려요. 처음 오셔도 괜찮아요." "정문 앞에서 모여요. 도착하면 모집자 화면의 출석 QR을 찍어 주세요."
post "15:00" "동네 공원 플로깅 함께해요" "동네 공원을 걸으며 쓰레기를 함께 주워요. 집게와 봉투는 나눠 드려요. 처음 오셔도 괜찮아요." "정문 앞에서 모여요. 도착하면 모집자 화면의 출석 QR을 찍어 주세요."

echo
echo "완료 · 남은 글"
sql "SELECT CONCAT('   ', a.id, ' · ', a.title, ' · ', a.status, ' · ', a.starts_at, ' ~ ', TIME(a.ends_at)) FROM activities a JOIN users u ON u.id = a.organizer_id WHERE u.email = '$H_EMAIL' AND a.status <> 'DELETED' ORDER BY a.starts_at"
echo "   [출석 시작]은 각 글 시작 30분 전부터, 신청·합류·체크인은 끝나기 30분 전까지예요."
