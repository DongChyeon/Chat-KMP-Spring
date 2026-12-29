#!/usr/bin/env bash
# 부숴보기: 늦게 커밋된 메시지를 재연결 이어받기(after)가 건너뛰는가, 겹쳐 읽기 폭을 얼마나 두면 잡히는가 (로드맵 3단계, ADR 0037·0039)
#
# 실행 (로컬 DB 전용):
#   docker compose up -d --wait
#   ./gradlew :server:bootRun
#   ./scripts/break-late-commit.sh [커밋 지연 초=5] [그사이 커밋되는 메시지 수=5]
#
# 메시지 전송은 WebSocket이라 curl로 보낼 수 없다. 그래서 메시지는 psql로 직접 넣는다.
# 늦은 메시지는 BEGIN → INSERT(id 확정) → pg_sleep → COMMIT으로, 서버의 저장 트랜잭션이 커밋 직전에 멈춘 상황을 흉내 낸다.
# 이력 조회는 실제 API(GET /api/rooms/{roomId}/messages?after=)로 한다.
set -euo pipefail

DELAY=${1:-5}
FAST=${2:-5}
BASE=${BASE_URL:-http://localhost:8080}
DB_CONTAINER=${DB_CONTAINER:-chat-kmp-spring-postgres-1}
H='Content-Type: application/json'
RUN=$(date +%s)
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT

sql() { docker exec "$DB_CONTAINER" psql -U chat -d chat -tA -c "$1"; }
json_string() { sed -n "s/.*\"$1\":\"\([^\"]*\)\".*/\1/p"; }
json_number() { sed -n "s/.*\"$1\":\([0-9][0-9]*\).*/\1/p"; }
ids_of() { grep -o '{"id":[0-9]*' | sed 's/{"id"://' || true; } # 이력 응답의 메시지 id들 (응답 순서 그대로)
now() { perl -MTime::HiRes=time -e 'printf "%.3f", time'; } # macOS date에는 %N이 없다
t() { printf '[t=%5.1fs]' "$(echo "$(now) - $T0" | bc)"; }

new_user() { # 닉네임 → "id 토큰"
  local email="late-$RUN-$1@test.com" token id
  curl -s -o /dev/null -H "$H" -X POST "$BASE/api/auth/signup" \
    -d "{\"email\":\"$email\",\"password\":\"password123\",\"nickname\":\"$1\"}"
  token=$(curl -s -H "$H" -X POST "$BASE/api/auth/login" \
    -d "{\"email\":\"$email\",\"password\":\"password123\",\"deviceId\":\"late\"}" | json_string accessToken)
  id=$(sql "select id from users where email = '$email'")
  echo "$id $token"
}

history_after() { # after → 응답 본문
  curl -s -H "Authorization: Bearer $READER_TOKEN" "$BASE/api/rooms/$ROOM_ID/messages?after=$1&size=100"
}

insert_message() { # 내용 → id (바로 커밋)
  sql "insert into messages (room_id, sender_id, type, content, created_at)
       values ($ROOM_ID, $SENDER_ID, 'TEXT', '$1', now()) returning id" | head -1
}

read -r SENDER_ID SENDER_TOKEN <<<"$(new_user sender)"
read -r READER_ID READER_TOKEN <<<"$(new_user reader)"
ROOM_ID=$(curl -s -H "$H" -H "Authorization: Bearer $SENDER_TOKEN" -X POST "$BASE/api/rooms/group" \
  -d '{"name":"늦은 커밋"}' | json_number id)
curl -s -o /dev/null -H "Authorization: Bearer $READER_TOKEN" -X POST "$BASE/api/rooms/$ROOM_ID/join"
echo "sender=$SENDER_ID, reader=$READER_ID, 그룹 방=$ROOM_ID, 커밋 지연=${DELAY}s, 그사이 메시지=${FAST}개"

T0=$(now)
RECEIVED=$(history_after 0 | ids_of)            # reader가 지금까지 받은 id (오름차순)
LAST_SEEN=$(echo "$RECEIVED" | tail -1)
echo
echo "===== 1. reader의 시작 상태 ====="
echo "$(t) 받은 것: [$(echo $RECEIVED | tr ' ' ',')] → lastSeen=$LAST_SEEN"

echo
echo "===== 2. 늦은 메시지: INSERT로 id를 받은 채 ${DELAY}초 동안 커밋하지 않는다 ====="
docker exec "$DB_CONTAINER" psql -U chat -d chat -tA -q -c "begin;
  insert into messages (room_id, sender_id, type, content, created_at)
    values ($ROOM_ID, $SENDER_ID, 'TEXT', '늦은 메시지', now()) returning id;
  select pg_sleep($DELAY);
  commit;" >"$TMP/late" &
LATE_PID=$!
sleep 0.5
echo "$(t) 늦은 메시지 INSERT (아직 커밋 전)"

for i in $(seq 1 "$FAST"); do
  id=$(insert_message "빠른 메시지 $i")
  echo "$(t) 빠른 메시지 $i → id=$id (바로 커밋)"
  sleep 0.3
done

echo
echo "===== 3. reader 재연결 #1 (늦은 메시지는 아직 커밋 전) ====="
PREV=$LAST_SEEN
GOT=$(history_after "$PREV" | ids_of)
RECEIVED=$(printf '%s\n%s\n' "$RECEIVED" "$GOT" | sed '/^$/d')
LAST_SEEN=$(echo "$RECEIVED" | tail -1)
echo "$(t) after=$PREV → 받음: [$(echo $GOT | tr ' ' ',')] → lastSeen=$LAST_SEEN"

wait "$LATE_PID"
LATE_ID=$(head -1 "$TMP/late" | tr -d '[:space:]')
echo "$(t) 늦은 메시지 커밋 → id=$LATE_ID"

echo
echo "===== 4. reader 재연결 #2, 겹쳐 읽기 없이 after=lastSeen ====="
GOT=$(history_after "$LAST_SEEN" | ids_of)
echo "$(t) after=$LAST_SEEN → 받음: [$(echo $GOT | tr ' ' ',')]"
echo "DB에는 있나: $(sql "select count(*) from messages where id = $LATE_ID")개 (id=$LATE_ID)"

caught() { echo "$1" | grep -qx "$LATE_ID" && echo "잡힘" || echo "놓침"; }

echo
echo "===== 5. 겹쳐 읽기 폭 K: 받은 것 중 최근 K개를 다시 읽는다 ====="
printf '%-4s %-8s %-10s %s\n' K after 결과 "다시 받은 개수"
TOTAL=$(echo "$RECEIVED" | wc -l | tr -d ' ')
for K in $(seq 0 "$TOTAL"); do
  if (( K >= TOTAL )); then AFTER=0; else AFTER=$(echo "$RECEIVED" | sed -n "$(( TOTAL - K ))p"); fi
  GOT=$(history_after "$AFTER" | ids_of)
  printf '%-4s %-8s %-10s %s\n' "$K" "$AFTER" "$(caught "$GOT")" "$(echo "$GOT" | sed '/^$/d' | wc -l | tr -d ' ')"
done

echo
echo "===== 6. 겹쳐 읽기 폭 T초: 마지막으로 받은 메시지보다 T초 이상 앞선 메시지 뒤부터 다시 읽는다 ====="
# 앱은 받은 메시지의 createdAt을 갖고 있다. 여기서는 같은 값을 DB에서 읽는다
LAST_AT=$(sql "select extract(epoch from created_at) from messages where id = $LAST_SEEN")
LATE_AT=$(sql "select extract(epoch from created_at) from messages where id = $LATE_ID")
echo "늦은 메시지의 created_at은 lastSeen보다 $(echo "$LAST_AT - $LATE_AT" | bc)초 앞"
printf '%-6s %-8s %-10s %s\n' T after 결과 "다시 받은 개수"
IDS=$(echo "$RECEIVED" | paste -sd, -)
for T in 0.5 1 2 3 5 10; do
  AFTER=$(sql "select coalesce(max(id), 0) from messages
               where id in ($IDS) and extract(epoch from created_at) < $LAST_AT - $T")
  GOT=$(history_after "$AFTER" | ids_of)
  printf '%-6s %-8s %-10s %s\n' "$T" "$AFTER" "$(caught "$GOT")" "$(echo "$GOT" | sed '/^$/d' | wc -l | tr -d ' ')"
done
